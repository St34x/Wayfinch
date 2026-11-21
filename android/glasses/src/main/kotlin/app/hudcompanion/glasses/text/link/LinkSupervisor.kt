// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The glue between one adapter and its [LinkWatch] (T1.450): feeds it the driver's typed link events and step lines,
 * keeps ONE pending timer at the watch's next due time, writes a [LinkDrop] for every end it sees, and hands a
 * timeout or a dead keep-alive to [onVerdict] (outside its lock). Every entry point is synchronized: events come from
 * the Bluetooth thread, the main looper and the timer thread. It also keeps, for the drop record (spec B-74), the
 * negotiated MTU of each arm (from the driver's `onMtuChanged` line) and the connection priority last asked for.
 */
@Suppress("TooManyFunctions") // reason: one entry point per link event plus the locked line parser (spec B-07)
internal class LinkSupervisor(
    private val clock: () -> Long,
    private val timer: LinkTimer,
    private val drops: LinkDropSink,
    private val onVerdict: (LinkVerdict) -> Unit,
) {
    private val watch = LinkWatch(clock)
    private var cancel: (() -> Unit)? = null
    private val hintFlow = MutableStateFlow<LinkHint?>(null)
    private val mtu = mutableMapOf<String, Int>()

    /** The clock time of the last keep-alive sent to each arm (`L` / `R`) not echoed yet: the echo's latency. */
    private val sentAt = mutableMapOf<String, Long>()

    /** Spec B-11, B-15, B-18, B-20: the upkeep of a ready link and the per-arm facts of the drop record. */
    val upkeep = LinkUpkeep(clock, timer)

    val hint: StateFlow<LinkHint?> = hintFlow.asStateFlow()

    @Volatile var battery: Int? = null

    /** The connection priority last asked of both arms ([PRIORITY_HIGH] at connect and in a turn); null = none yet. */
    @Volatile var priority: String? = null

    /**
     * [background]: spec B-34, a background connect (`DriverHooks.autoConnect`): its GATT step has no time limit. A
     * "Close the Even app" hint of an earlier link goes: this attempt finds out again whether the Even app holds them.
     */
    @Synchronized
    fun connectStarted(background: Boolean = false) {
        priority = PRIORITY_HIGH // the driver asks HIGH first on every arm's connect (spec B-06)
        if (hintFlow.value == LinkHint.CLOSE_VENDOR_APP) hintFlow.value = null
        sentAt.clear() // a keep-alive of an earlier link gives no latency to this one's echo
        watch.connectStarted(background)
        rearm()
    }

    /** True while both arms answered auth (or the soft wait passed) and the link did not end since. */
    val isUp: Boolean
        @Synchronized get() = watch.upSince != null

    /**
     * One driver line. Spec B-07: the MTU of each arm is kept; an MTU under [MTU_FLOOR] fails the attempt
     * (`mtu_low`, drop record, [LinkVerdict.MtuLow] to [onVerdict] outside the lock); an MTU line while no attempt
     * runs and no link is up (a late callback of a client already closed) is ignored.
     */
    fun line(text: String) {
        upkeep.line(text)
        val low = synchronized(this) { lineLocked(text) }
        if (low) onVerdict(LinkVerdict.MtuLow)
    }

    /** [line] under the lock; true when the line was an MTU under the floor (the attempt is over). */
    private fun lineLocked(text: String): Boolean {
        val seen = mtuOf(text)
        val arm = seen?.takeIf { watch.step != null || watch.upSince != null } // else a late callback: ignored
        arm?.let { mtu[it.first] = it.second }
        val low = arm != null && arm.second < MTU_FLOOR
        if (low) {
            recorder.record(End(checkNotNull(arm).first, null, LinkDrop.US, MTU_LOW, MTU_LOW))
            watch.down()
            upkeep.down()
        }
        val late = seen != null && arm == null
        val changed = low || (!late && stepLine(text))
        if (changed) rearm()
        return low
    }

    /** A CCCD write or answer, or a step's progress line; false when the line moves nothing. */
    private fun stepLine(text: String): Boolean {
        val answer = LinkWatch.cccdAnswerOf(text)
        val step = LinkWatch.stepOf(text)
        when {
            answer != null -> watch.cccd.done(answer)
            text.startsWith(LinkWatch.CCCD_WRITE) -> watch.cccd.written()
            step != null -> watch.progressed(step)
            else -> return false
        }
        return true
    }

    @Synchronized
    fun authenticated() {
        hintFlow.value = null
        watch.authenticated()
        upkeep.up()
        rearm()
        event("ready")
    }

    fun authRefused() {
        vendorAppConflict("auth_refused")
    }

    /** The "Close the Even app" hint, with one `vendor_app_conflict` event when it was not shown already. */
    private fun vendorAppConflict(cause: String) {
        if (hintFlow.value != LinkHint.CLOSE_VENDOR_APP) event("vendor_app_conflict cause=$cause")
        hintFlow.value = LinkHint.CLOSE_VENDOR_APP
    }

    /** One event line of the glasses log (`ev=<name> key=value ...`), through the adapter's masked log. */
    private fun event(text: String) {
        runCatching { upkeep.actions.note("ev=$text") }
    }

    /** Spec B-03: no pin and no bonded G2 pair: nothing is dialled, the user is told to pair the glasses first. */
    fun notBonded() {
        hintFlow.value = LinkHint.PAIR_FIRST
    }

    /** A keep-alive went to one arm (`L` / `R`): one `keepalive` event; its send time waits for that arm's echo. */
    @Synchronized
    fun keepAliveSent(left: Boolean) {
        val arm = if (left) ECHO_LEFT else ECHO_RIGHT
        sentAt[arm] = clock()
        event("keepalive dir=tx arm=$arm")
        watch.keepAliveSent(left)
        upkeep.keepAliveSent(left)
        rearm()
    }

    /** An echo of [side] (`L` / `R`): one `keepalive` event with the time since that arm's send and its last RSSI. */
    @Synchronized
    fun echo(side: String) {
        val latency = sentAt.remove(side)?.let { clock() - it }
        val facts = upkeep.stamps.facts()
        val rssi = if (side == ECHO_LEFT) facts.rssiLeft else facts.rssiRight
        event("keepalive dir=rx arm=$side latency_ms=${latency ?: ABSENT} rssi=${rssi ?: ABSENT}")
        watch.echo(side)
        rearm()
    }

    @Synchronized
    fun armDropped(
        side: String,
        status: Int,
    ) {
        event("arm_drop arm=$side gatt_status=$status")
        val by = LinkDrop.closedByOf(status)
        recorder.record(End(side, status, by, REASON_ARM_DROP, if (by == LinkDrop.REMOTE) FIRMWARE else RADIO))
        watch.down()
        upkeep.down()
        rearm()
    }

    /** The link went down for another reason (release, our own close): nothing more is due. */
    @Synchronized
    fun down() {
        watch.down()
        upkeep.down()
        rearm()
    }

    private fun rearm() {
        cancel?.invoke()
        cancel = null
        val due = watch.nextDueAt() ?: return
        cancel = timer.after(maxOf(0L, due - clock())) { fire() }
    }

    private fun fire() {
        val verdict =
            synchronized(this) {
                cancel = null
                val before = recorder.stateNow()
                val lived = watch.upSince?.let { clock() - it }
                val found = watch.check()
                when (found) {
                    is LinkVerdict.StepTimedOut -> {
                        val reason = "timeout-${found.step.name.lowercase()}"
                        recorder.record(End(ARM_BOTH, null, LinkDrop.US, reason, STEP_TIMEOUT), lived, before)
                        upkeep.down()
                    }

                    LinkVerdict.AuthUnacked -> {
                        // spec B-09: the soft wait passed and the link goes on. An unanswered auth is not a refusal,
                        // so the event line only, no "Close the Even app" hint (that is for a refusal, [authRefused])
                        event("vendor_app_conflict cause=auth_unacked")
                    }

                    LinkVerdict.KeepAliveDead -> {
                        val end = End(ARM_RIGHT, null, LinkDrop.US, REASON_KEEPALIVE, KEEPALIVE_MISS)
                        recorder.record(end, lived, before)
                        upkeep.down()
                    }

                    LinkVerdict.Fine, LinkVerdict.MtuLow -> {} // MtuLow comes from [line], never from the watch
                }
                rearm()
                found
            }
        if (verdict != LinkVerdict.Fine) onVerdict(verdict)
    }

    private val recorder = Recorder()

    /** Writes the drop records (spec B-74) from the watch, the MTU per arm, the priority and the battery. */
    private inner class Recorder {
        /** Spec B-74 `state_before`: ready, connecting_<step> or idle, read before the watch moves on. */
        fun stateNow(): String {
            val step = watch.step
            return when {
                watch.upSince != null -> STATE_READY
                step != null -> "connecting_${step.name.lowercase()}"
                else -> STATE_IDLE
            }
        }

        fun record(
            end: End,
            lived: Long? = watch.upSince?.let { clock() - it },
            before: String = stateNow(),
        ) {
            val now = clock()
            val drop =
                LinkDrop(
                    arm = end.arm,
                    gattStatus = end.status,
                    closedBy = end.closedBy,
                    reason = end.reason,
                    livedMs = lived,
                    lastSentAgoMs = watch.lastSentAt?.let { now - it },
                    lastEchoAgoMs = watch.lastEchoAt?.let { now - it },
                    glassesBattery = battery,
                    stateBefore = before,
                    endedBy = end.endedBy,
                    mtuLeft = mtu[LEFT],
                    mtuRight = mtu[ARM_RIGHT],
                    priority = priority,
                    arms = upkeep.stamps.facts(),
                )
            runCatching { drops.drop(drop) }
        }
    }

    /** What ended the link: arm, GATT status, who closed it, our reason and the spec's `ended_by` cause. */
    private data class End(
        val arm: String,
        val status: Int?,
        val closedBy: String,
        val reason: String,
        val endedBy: String,
    )

    internal companion object {
        const val ARM_BOTH = "BOTH"
        const val ARM_RIGHT = "RIGHT"
        const val LEFT = "LEFT"
        const val REASON_ARM_DROP = "arm-drop"
        const val REASON_KEEPALIVE = "keepalive-missed"
        const val PRIORITY_HIGH = "high"
        const val PRIORITY_BALANCED = "balanced"
        const val STATE_READY = "ready"
        const val STATE_IDLE = "idle"

        /** Spec B-74 `ended_by` values made here (user, pin, permission, bt_off, process: no producer yet). */
        const val RADIO = "radio"
        const val FIRMWARE = "firmware"
        const val KEEPALIVE_MISS = "keepalive_miss"
        const val STEP_TIMEOUT = "step_timeout"

        /** Spec B-07: the firmware's MTU minimum; a lower negotiated MTU fails the attempt with reason [MTU_LOW]. */
        const val MTU_FLOOR = 247
        const val MTU_LOW = "mtu_low"

        /** The arm names of the keep-alive and its echo (the driver's `L` / `R`), and a value not known yet. */
        private const val ECHO_LEFT = "L"
        private const val ECHO_RIGHT = "R"
        private const val ABSENT = "-"

        private val MTU_LINE = Regex("""^G2: onMtuChanged (LEFT|RIGHT) mtu=(\d+) status=0\b""")

        /** The arm and value of a successful `onMtuChanged` driver line, else null. */
        fun mtuOf(line: String): Pair<String, Int>? =
            MTU_LINE.find(line)?.let { m -> m.groupValues[2].toIntOrNull()?.let { m.groupValues[1] to it } }
    }
}
