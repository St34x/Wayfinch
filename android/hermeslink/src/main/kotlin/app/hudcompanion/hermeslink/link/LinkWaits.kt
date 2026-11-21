// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationResult
import app.hudcompanion.hermeslink.link.backoff.ReconnectBackoff
import app.hudcompanion.hermeslink.link.state.LinkCodes
import app.hudcompanion.hermeslink.link.state.LinkDecision
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.Next
import java.time.Duration

/**
 * SF2: which backoff call serves which decision; null means no automatic attempt. Called only under the facade's
 * lock ([ReconnectBackoff] is single-owner). Moved out of `HermesLink` unchanged (REV r3 SF-1).
 */
internal fun ReconnectBackoff.waitFor(
    decision: LinkDecision,
    event: LinkEvent,
): Duration? =
    when (val next = decision.next) {
        Next.ReconnectNow -> {
            Duration.ZERO.also { onSuperseded() }
        }

        is Next.Backoff -> {
            if (event is LinkEvent.Refused) {
                onRefused(next.atLeast?.takeIf { it > Duration.ZERO })
            } else {
                maxOf(onDropped(), next.atLeast ?: Duration.ZERO)
            }
        }

        Next.WaitForTap, Next.Stop -> {
            null
        }
    }

/** The status of a revoked link: `PERSIST_FAILED` while the run's flag write failed. */
internal fun revokedStatus(result: RevocationResult?): LinkStatus =
    LinkStatus(LinkState.REVOKED, fault = LinkFault.PERSIST_FAILED.takeIf { result?.persistFailed == true })

/**
 * T1.393 (ARC-2): the status after one decided [event] on [network]: the state the [decision] names (or the one
 * held), the hop the event names, and the run of unmarked `403`s, which every other event ends. Not connected, no
 * error; the caller adds the fault and whether the link runs. Labels only: the decision alone acts.
 */
internal fun LinkStatus.after(
    decision: LinkDecision,
    event: LinkEvent,
    network: LinkNetwork,
): LinkStatus {
    val hop = LinkCodes.hop(event, network)
    val denied = if (hop == LinkHop.DENIED) minOf(deniedInRow + 1, DENIED_IN_ROW_REFUSED) else 0
    return LinkStatus(decision.state ?: state, hop = hop, deniedInRow = denied)
}

/**
 * T1.375 (rule L6, matrix E18/E90): why an attempt ended with no socket and the facade armed the next backoff wait
 * itself. [word] is the one fixed word of the `link: rearm` line: no host, token, identity or exception text.
 */
internal enum class Rearm(
    val word: String,
) {
    /** The planner refused the plan (no identity, a bad origin, a store that did not load). */
    PLAN("plan"),

    /** The attempt threw: a store or Keystore read, the planner or the socket open. */
    THROWN("thrown"),

    /** `open` made no socket with no hold left, no live connection and a state that allows automatic attempts. */
    OPEN("open"),
}

/** The states in which no automatic attempt is made: only a tap ([LinkState.REENROL]) or nothing ends them. */
internal val NO_AUTOMATIC: Set<LinkState> = setOf(LinkState.REENROL, LinkState.UPDATE_APP, LinkState.REVOKED)

/**
 * T1.411 (review T1.375 I3, S3 I-08 / I-15): the shortest time between two `HermesLink.retryNow()` calls that make an
 * attempt; a call inside it reads nothing and drops nothing. Callers (the network trigger, Try again) need no own
 * debounce for safety: a flapping network or a fast tapper gets at most one attempt per floor.
 */
internal val RETRY_NOW_FLOOR: Duration = Duration.ofSeconds(RETRY_NOW_FLOOR_S)

private const val RETRY_NOW_FLOOR_S = 5L
