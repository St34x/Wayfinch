// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

/** Spec K-10: the shared connect window of both arms' radio links. */
private const val GATT_WINDOW_MS = 20_000L

/** Spec K-10 / B-06: each GATT step (MTU, discovery, every CCCD write). */
private const val GATT_STEP_MS = 5_000L

/** Spec K-10 / B-09: the soft wait for both arms' auth answers. */
private const val AUTH_SOFT_WAIT_MS = 6_000L

/**
 * One connect step with its own time limit (T1.450): a step that does not finish in time fails the attempt, so the
 * link never stays "Connecting" forever. GATT = both arms' radio links, MTU = the MTU exchange, DISCOVERY = service
 * discovery and notification set-up up to "both sides initialized", AUTH = the soft wait for both arms' auth answers
 * (spec K-10: 20 s window, 5 s per GATT step, 6 s soft auth wait; an AUTH timeout is not a failure, see [LinkVerdict]).
 */
public enum class LinkStep(
    public val limitMs: Long,
) {
    GATT(GATT_WINDOW_MS),
    MTU(GATT_STEP_MS),
    DISCOVERY(GATT_STEP_MS),
    AUTH(AUTH_SOFT_WAIT_MS),

    /**
     * Spec B-06: one notification set-up write (CCCD, `N` then `A`) and its answer. Its own track beside the steps
     * above (the driver queues the writes during discovery and starts auth before they are answered), never passed to
     * [LinkWatch.progressed]; a write the arm refuses or leaves unanswered for 5 s fails the attempt ([CccdWatch]).
     */
    CCCD(GATT_STEP_MS),
}

/** What [LinkWatch.check] found due now. */
public sealed interface LinkVerdict {
    public data object Fine : LinkVerdict

    /** The step ran out of time: the attempt fails (who closed: us); AUTH is the exception, see [AuthUnacked]. */
    public data class StepTimedOut(
        val step: LinkStep,
    ) : LinkVerdict

    /** Spec B-09: no auth answer of both arms in 6 s: the link goes on as ready, counted as an Even-app conflict. */
    public data object AuthUnacked : LinkVerdict

    /** Two keep-alive echoes of the right arm missed in a row: the link is dead, reconnect. */
    public data object KeepAliveDead : LinkVerdict

    /** Spec B-07: an arm negotiated an MTU under the firmware minimum (247): the attempt fails (`mtu_low`). */
    public data object MtuLow : LinkVerdict
}

/**
 * The timer rules of one glasses link, without I/O and with an injected clock (T1.450): per-step connect timeouts,
 * the CCCD write deadlines ([cccd]), and the keep-alive liveness rule (an echo of the right arm due [ECHO_WAIT_MS]
 * after its keep-alive; [MISSES_TO_DROP] misses in a row = dead). The caller calls [check] at [nextDueAt] (one timer,
 * on its own thread). Remembers the last keep-alive sent and the last echo received for the drop log. Not
 * thread-safe: one caller thread.
 */
public class LinkWatch(
    private val clock: () -> Long,
) {
    public var step: LinkStep? = null
        private set
    private var stepSince = 0L
    private var stepLimit: Long? = null // spec B-34: null = no limit (the GATT step of a background connect)
    private var echoDueAt: Long? = null
    private var misses = 0

    /** Wall-clock-free stamps (the caller's clock) of the last keep-alive sent / echo received; null = none yet. */
    public var lastSentAt: Long? = null
        private set
    public var lastEchoAt: Long? = null
        private set

    /** The time the link answered auth (both arms); null while not connected. */
    public var upSince: Long? = null
        private set

    /** Spec B-06: the CCCD write deadlines, active while a link is being set up or up. */
    public val cccd: CccdWatch = CccdWatch(clock) { step != null || upSince != null }

    public fun connectStarted(background: Boolean = false) {
        misses = 0
        echoDueAt = null
        upSince = null
        cccd.clear()
        step = LinkStep.GATT
        stepLimit = if (background) null else LinkStep.GATT.limitMs
        stepSince = clock()
    }

    /** A step's progress line: moves forward to [next] (never back) and restarts that step's time limit. */
    public fun progressed(next: LinkStep) {
        val now = step ?: return
        if (next.ordinal < now.ordinal) return
        step = next
        stepLimit = next.limitMs
        stepSince = clock()
    }

    /** Both arms answered auth: no step is pending, the keep-alive rule starts fresh. */
    public fun authenticated() {
        step = null
        misses = 0
        echoDueAt = null
        upSince = clock()
    }

    /** The link is down (drop, timeout, release): nothing is due until the next [connectStarted]. */
    public fun down() {
        step = null
        echoDueAt = null
        upSince = null
        cccd.clear()
    }

    public fun keepAliveSent(left: Boolean) {
        val now = clock()
        lastSentAt = now
        if (!left && upSince != null) echoDueAt = now + ECHO_WAIT_MS
    }

    /** An echo of [side] ("L" or "R"); the right arm's echo clears the misses. */
    public fun echo(side: String) {
        lastEchoAt = clock()
        if (side == RIGHT) {
            echoDueAt = null
            misses = 0
        }
    }

    /** When [check] must run next; null = nothing due. */
    public fun nextDueAt(): Long? {
        val stepDue = if (step == null) null else stepLimit?.let { stepSince + it }
        return listOfNotNull(stepDue, cccd.dueAt(), echoDueAt).minOrNull()
    }

    /** What is due now; a failure or a dead link also ends the watch, an unanswered auth makes it ready. */
    public fun check(): LinkVerdict {
        val now = clock()
        val verdict =
            if (cccd.overdue(now)) LinkVerdict.StepTimedOut(LinkStep.CCCD) else stepVerdict(now) ?: echoVerdict(now)
        when (verdict) {
            LinkVerdict.AuthUnacked -> authenticated()
            LinkVerdict.Fine -> Unit
            else -> down()
        }
        return verdict
    }

    /**
     * The current step ran out of time: AUTH goes on (spec B-09), any other step fails; null = in time or none. Spec
     * B-34: the GATT step of a background connect has no limit and never times out.
     */
    private fun stepVerdict(now: Long): LinkVerdict? {
        val current = step ?: return null
        val limit = stepLimit
        return when {
            limit == null || now - stepSince < limit -> null
            current == LinkStep.AUTH -> LinkVerdict.AuthUnacked
            else -> LinkVerdict.StepTimedOut(current)
        }
    }

    /** The keep-alive rule: one more miss when the right arm's echo is overdue; [MISSES_TO_DROP] in a row = dead. */
    private fun echoVerdict(now: Long): LinkVerdict {
        val due = echoDueAt
        if (due == null || now < due) return LinkVerdict.Fine
        echoDueAt = null
        misses++
        return if (misses >= MISSES_TO_DROP) LinkVerdict.KeepAliveDead else LinkVerdict.Fine
    }

    public companion object {
        public const val ECHO_WAIT_MS: Long = 5_000L
        public const val MISSES_TO_DROP: Int = 2
        private const val RIGHT = "R"

        /** Driver lines of a CCCD write (`<prefix><uuid>`) and its answer (`<prefix><arm> <uuid> status=N`). */
        public const val CCCD_WRITE: String = "G2: cccd-write "
        public const val CCCD_DONE: String = "G2: cccd-done "

        /** The answer line's verdict: true = written (status 0), false = refused; null = not an answer line. */
        public fun cccdAnswerOf(line: String): Boolean? =
            if (line.startsWith(CCCD_DONE)) line.endsWith(" status=0") else null

        /** The driver log line that moves the watch to [step], or null (prefixes of lines the driver logs today). */
        public fun stepOf(line: String): LinkStep? {
            val mtuDone = line.startsWith("G2: onMtuChanged ") || line.startsWith("G2: requestMtu returned false")
            return when {
                line.startsWith("G2: Connected to ") -> LinkStep.MTU
                mtuDone -> LinkStep.DISCOVERY
                line.startsWith("G2: Both sides initialized") -> LinkStep.AUTH
                else -> null
            }
        }
    }
}
