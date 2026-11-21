// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import java.time.Duration
import java.time.Instant

/**
 * The link's reconnect waits (T1.24g; the T1.24 notes of 2026-10-17 "reconnect flapping", "close `4410` and backoff"
 * and the `429`/`503` rule). Steps 1, 2, 4 ... capped at 60 s; [jitter] (a value in 0..1, any other value counts as
 * 0) shortens a wait by up to a fifth, so a wait is never longer than its step. The step goes back to 1 only when a
 * connection stayed up for at least 60 s; a drop sooner continues the sequence, so a server that accepts and closes
 * at once cannot make the phone reconnect every second. Close `4410` is outside the sequence ([onSuperseded]). A
 * refused upgrade never resets the step. Pure and single-owner (not thread-safe): the owner asks it for the next wait
 * whenever `LinkStates` answers `Next.Backoff`, and waits at least that `Backoff`'s `atLeast` as well.
 */
public class ReconnectBackoff(
    private val clock: () -> Instant,
    private val jitter: () -> Double,
) {
    /** The step of the next wait: 1 is 1 s, 2 is 2 s, 3 is 4 s and so on; from step 7 on 60 s. */
    public var step: Int = 1
        private set

    private var upSince: Instant? = null
    private var superseded = false

    /** A `welcome` at [at]. Right after a `4410` the up time of the connection before it goes on. */
    public fun onConnected(at: Instant = clock()) {
        if (!superseded || upSince == null) upSince = at
        superseded = false
    }

    /**
     * The connection or the attempt ended at [at] (lost, closed, or no `welcome`): the next wait. The step goes back to
     * 1 first only if a connection was up for 60 s; a `4410` reconnect that fails before its `welcome` never resets it.
     */
    public fun onDropped(at: Instant = clock()): Duration {
        val up = upSince?.takeUnless { superseded }
        if (up != null && !at.isBefore(up.plus(RESET_AFTER))) step = 1
        return next()
    }

    /**
     * A refused upgrade (`429`, `503` and the others): max([floor], the next step); the step is never reset. [floor] is
     * null or a `Retry-After` in 0 < floor <= [MAX_REFUSED_FLOOR] (the clamp of `LinkEvents`); anything else throws
     * [IllegalArgumentException] (security N3).
     */
    public fun onRefused(floor: Duration?): Duration {
        require(floor == null || (floor > Duration.ZERO && floor <= MAX_REFUSED_FLOOR)) { "floor out of range" }
        return maxOf(next(), floor ?: Duration.ZERO)
    }

    /** Close `4410`: the reconnect at once, outside the sequence: no step change, and no drop for the 60 s rule. */
    public fun onSuperseded() {
        superseded = true
    }

    /** The link was stopped: the up-time chain ends (no up time, no `4410` carry), the step is kept (QA info 2). */
    public fun onStopped() {
        upSince = null
        superseded = false
    }

    private fun next(): Duration {
        val base = minOf(FIRST_MILLIS shl (step - 1), CAP_MILLIS)
        val share = jitter().takeIf { it in 0.0..1.0 } ?: 0.0
        step = minOf(step + 1, LAST_STEP)
        upSince = null
        superseded = false
        return Duration.ofMillis(base - (base * MAX_SHORTENING * share).toLong())
    }

    public companion object {
        /** The largest [onRefused] floor: `LinkEvents` clamps `Retry-After` to 1..3600 s. */
        public val MAX_REFUSED_FLOOR: Duration = Duration.ofSeconds(3600)

        private const val FIRST_MILLIS = 1_000L
        private const val CAP_MILLIS = 60_000L
        private const val LAST_STEP = 7
        private const val MAX_SHORTENING = 0.2
        private val RESET_AFTER: Duration = Duration.ofSeconds(60)
    }
}
