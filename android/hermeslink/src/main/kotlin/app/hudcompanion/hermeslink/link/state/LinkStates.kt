// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationResult
import app.hudcompanion.core.revoke.RevocationSequence
import java.time.Duration
import java.time.Instant

/**
 * The link's state over [LinkCodes]: the only place an event reaches the [RevocationSequence], always as
 * `onSignal(decision.revoked)`, i.e. "the classifier answered `Revoked`" (2026-10-23 note under T1.24), and before
 * the state changes. After [LinkState.REVOKED] every later event is ignored, so the sequence runs once. Re-enrol and
 * the other states wipe nothing. [now] is the clock for the minimum waits. [LinkState.REVOKED] holds for the life of
 * this object, also after the flag on disk is cleared; re-enrolment needs a new link.
 *
 * The sequence's hooks run while this object's lock is held: a hook must not wait for a thread that calls
 * [LinkStates], and an event a hook feeds back is ignored, so the sequence cannot re-run inside itself.
 *
 * [stale] (T1.376a, B1, SEC-SPEC-01): asked only for a revocation signal; true means the signal came on a session or
 * attempt of an identity generation that is no longer the current one (a re-enrolment replaced it). Such a signal
 * never runs the sequence (no flag, no wipe, no route): the decision is a plain stop with no state change.
 */
public class LinkStates(
    private val sequence: RevocationSequence,
    private val stale: () -> Boolean = { false },
    private val now: () -> Instant,
) {
    private var current = LinkState.NO_CONNECTION
    private var notBefore: Instant = Instant.MIN
    private var lastWasImmediate = false
    private var connectedAt: Instant? = null
    private var tapUsed = false
    private var revoking = false
    private var lastResult: RevocationResult? = null

    public val state: LinkState get() = synchronized(this) { current }

    /**
     * Takes one event. A `4410` right after an immediate reconnect gives the next backoff step instead, unless the
     * connection it closes was up for [REARM_AFTER] ([onConnected]); another event re-arms it. So at most every other
     * attempt is immediate, also when the server sends a `welcome` and then `4410` on every connection, and the phone
     * cannot loop. A `4410` inside a minimum wait gives `Backoff` for the rest of it, so `next` and [mayConnect] agree.
     * A minimum wait only grows (a later event of the same connection keeps the `4409` hold). In [LinkState.REENROL]
     * and [LinkState.UPDATE_APP] an event that does not follow a granted attempt ([tryAgain]) is ignored; only the
     * revocation signal is still taken.
     */
    @Synchronized
    public fun on(event: LinkEvent): LinkDecision {
        if (current == LinkState.REVOKED || revoking) return AFTER_REVOKED
        val decided = LinkCodes.decide(event)
        return if (!decided.revoked && current in HELD && !tapUsed) LinkDecision(null, heldNext()) else take(decided)
    }

    private fun take(decided: LinkDecision): LinkDecision {
        if (decided.revoked && stale()) return STALE_SIGNAL
        revoke(decided.revoked)
        val decision = decided.copy(next = nextFor(decided.next))
        lastWasImmediate = decision.next == Next.ReconnectNow
        connectedAt = null
        tapUsed = false
        decision.state?.let { current = it }
        (decision.next as? Next.Backoff)?.atLeast?.let { notBefore = maxOf(notBefore, now().plus(it)) }
        return decision
    }

    /**
     * The `welcome` arrived (T1.24b calls this): its time counts for the [REARM_AFTER] rule of the next `4410`, and a
     * re-enrol or update state is over, because the server took this token and this protocol version.
     */
    @Synchronized
    public fun onConnected() {
        if (current == LinkState.REVOKED) return
        connectedAt = now()
        tapUsed = false
        if (current in HELD) current = LinkState.NO_CONNECTION
    }

    /**
     * The link may start an attempt of its own now: not revoked, re-enrol or update, and past any minimum wait. False
     * while the revocation sequence runs, so a step hook on this thread never gets the pre-revoke answer.
     */
    @Synchronized
    public fun mayConnect(): Boolean = !revoking && current !in NO_AUTOMATIC && !now().isBefore(notBefore)

    /**
     * The re-enrol state's "Try again": true grants one attempt; false until its event arrives, and while revoking.
     * With [spend] false it only answers, so the facade asks before it builds a plan (SEC SF-9).
     */
    @Synchronized
    public fun tryAgain(spend: Boolean = true): Boolean {
        val granted = !revoking && current == LinkState.REENROL && !tapUsed
        if (granted && spend) tapUsed = true
        return granted
    }

    /** The rest of the minimum wait; zero without one (REV SF-12). */
    @Synchronized
    public fun holdLeft(): Duration {
        val at = now()
        return if (at.isBefore(notBefore)) Duration.between(at, notBefore) else Duration.ZERO
    }

    /**
     * The start re-run (SEC N-9): [run] (the wiring's `resumeAtStart`) runs as a revocation, so `revoking` holds for
     * its hooks, and a result ends in [LinkState.REVOKED]. A throw from [run] reaches the caller. In
     * [LinkState.REVOKED] it runs again only while the last run's flag write failed (SEC SF-11): the re-run reads the
     * flag, which commits it again, so a disk that recovered while the process lives gets the flag before it ends.
     */
    @Synchronized
    public fun resumeAtStart(run: () -> RevocationResult?): RevocationResult? {
        if (current == LinkState.REVOKED && lastResult?.persistFailed != true) return null
        revoking = true
        val result =
            try {
                run()
            } finally {
                revoking = false
            }
        result?.let {
            lastResult = it
            current = LinkState.REVOKED
        }
        return result
    }

    /** The result of the last sequence run, or null before one: a failed flag write is `persistFailed` (T1.24h). */
    public val lastRevocation: RevocationResult? get() = synchronized(this) { lastResult }

    private fun revoke(revoked: Boolean) {
        revoking = true
        try {
            sequence.onSignal(revoked)?.let { lastResult = it }
        } finally {
            revoking = false
        }
    }

    /**
     * `4410` is immediate at most every other time unless the connection was up for [REARM_AFTER], never while the
     * state allows no automatic attempt, and never inside a minimum wait: the hold is checked before the
     * every-other-time rule, so a `4410` inside a hold keeps the hold's `atLeast` (security N2).
     */
    private fun nextFor(next: Next): Next =
        when {
            next != Next.ReconnectNow -> next
            current in HELD -> heldNext()
            now().isBefore(notBefore) -> Next.Backoff(atLeast = Duration.between(now(), notBefore))
            lastWasImmediate && connectedAt?.let { now().isBefore(it.plus(REARM_AFTER)) } != false -> Next.Backoff()
            else -> next
        }

    private fun heldNext(): Next = if (current == LinkState.REENROL) Next.WaitForTap else Next.Stop

    private companion object {
        val AFTER_REVOKED = LinkDecision(LinkState.REVOKED, Next.Stop)
        val STALE_SIGNAL = LinkDecision(null, Next.Stop)
        val HELD = setOf(LinkState.REENROL, LinkState.UPDATE_APP)
        val NO_AUTOMATIC = HELD + LinkState.REVOKED

        /** How long a welcomed connection must be up before a second `4410` in a row is immediate again. */
        val REARM_AFTER: Duration = Duration.ofSeconds(60)
    }
}
