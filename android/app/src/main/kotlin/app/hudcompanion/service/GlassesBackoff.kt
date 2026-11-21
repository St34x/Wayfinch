// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

/**
 * The waits of [GlassesReconnect] (T1.450): 2, 6, 10, 10 ... s, each with +-25 % jitter ([random] in 0..1, 0.5 = no
 * jitter). The ladder starts again at 2 s once the glasses stayed connected for 30 s ([up] then [down]). After 10 min
 * without the glasses (no link since the first drop or failed attempt) the policy is "waiting for glasses" (spec
 * B-34): its attempts are background connects with no time limit, and a wait is armed only when such a connect itself
 * failed (the ladder's last step). [attempt] is the number of attempts since the last link. The last step of the ladder
 * ([maxMs], setting `link.retry_max_s`; no step is longer) and the 10 min ([waitingAfterMs], setting
 * `link.waiting_after_s`; null = never wait, the ladder goes on) are read at each use.
 */
internal class GlassesBackoff(
    private val clock: () -> Long,
    private val maxMs: () -> Long = { LADDER_MS.last() },
    private val waitingAfterMs: () -> Long? = { WAITING_AFTER_MS },
    private val random: () -> Double = { NO_JITTER }, // last: a trailing lambda is the jitter source
) {
    private var step = 0
    private var upSince: Long? = null
    private var downSince: Long? = null

    val attempt: Int get() = step

    /** No link for [waitingAfterMs]: waiting for glasses, with no time limit (left only by [up] or [reset]). */
    fun waiting(): Boolean = waitingAt()?.let { clock() >= it } ?: false

    /** The clock time [waiting] turns true (the 10 min mark); null while up, after a [reset] or with no waiting. */
    fun waitingAt(): Long? {
        val after = waitingAfterMs() ?: return null
        return downSince?.let { it + after }
    }

    fun delayMs(): Long {
        val max = maxMs()
        val base = if (step >= LADDER_MS.lastIndex) max else minOf(LADDER_MS[step], max)
        val spread = (random().coerceIn(0.0, 1.0) * 2 - 1) * JITTER
        return (base * (1 + spread)).toLong()
    }

    /** The wait ran out and an attempt follows: the next wait is longer. */
    fun fired() {
        step = minOf(step + 1, MAX_STEP)
    }

    /** A fresh start (the user's Connect, a session open, back in range): the ladder and the 10 min start again. */
    fun reset() {
        step = 0
        downSince = null
    }

    fun up() {
        upSince = clock()
        downSince = null
    }

    /** The adapter that was up is gone without a drop line (Stop, Cancel): its uptime counts for nothing. */
    fun forgetUp() {
        upSince = null
    }

    fun down() {
        upSince?.let { if (clock() - it >= UP_RESET_MS) step = 0 }
        upSince = null
        if (downSince == null) downSince = clock()
    }

    internal companion object {
        val LADDER_MS = longArrayOf(2_000L, 6_000L, 10_000L)
        const val JITTER = 0.25
        const val NO_JITTER = 0.5
        const val UP_RESET_MS = 30_000L
        const val WAITING_AFTER_MS = 10 * 60_000L
        const val MAX_STEP = 1_000 // the attempt count for the drop log; the ladder stays at its last value
    }
}
