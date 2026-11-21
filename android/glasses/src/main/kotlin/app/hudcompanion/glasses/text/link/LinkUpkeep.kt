// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

/**
 * The upkeep of a ready link (T1.450), on the supervisor's timer thread and with an injected clock: spec B-20 one time
 * sync (0x80:128, both arms) every [TIME_SYNC_MS] while the link is up; B-15 one RSSI read of each arm with its
 * keep-alive; B-11 a [INFO_REPLY_WAIT_MS] wait for the device-info reply after each request (the driver's
 * [INFO_ASKED] line), an unanswered one logged as [NO_INFO_REPLY] (the next poll comes per K-11); B-18 the per-arm
 * stamps ([stamps]). Thread-safe (own lock); [actions] is set by the adapter before the first connect.
 */
public class LinkUpkeep(
    private val clock: () -> Long,
    private val timer: LinkTimer,
    wall: () -> Long = System::currentTimeMillis,
) {
    public val stamps: ArmStamps = ArmStamps(clock, wall)

    @Volatile public var actions: LinkActions = object : LinkActions {}

    private val info = ReplyWait(clock, INFO_REPLY_WAIT_MS)
    private var syncCancel: (() -> Unit)? = null
    private var infoCancel: (() -> Unit)? = null

    /** The link is ready: the hourly time sync starts (the driver syncs once itself at auth). */
    @Synchronized
    public fun up() {
        syncCancel?.invoke()
        syncCancel = timer.after(TIME_SYNC_MS) { sync() }
    }

    private fun sync() {
        synchronized(this) {
            if (syncCancel == null) return
            syncCancel = timer.after(TIME_SYNC_MS) { sync() }
        }
        actions.syncTime()
    }

    /** The link is down: nothing more is due. */
    @Synchronized
    public fun down() {
        syncCancel?.invoke()
        syncCancel = null
        infoCancel?.invoke()
        infoCancel = null
        info.answered()
    }

    /** A keep-alive went to the arm: its RSSI is read with it (spec B-15). */
    public fun keepAliveSent(left: Boolean) {
        actions.readRssi(left)
    }

    /** A driver line: the device-info request starts the reply wait, a firmware line is kept. */
    public fun line(text: String) {
        if (text == INFO_ASKED) asked() else stamps.firmwareLine(text)
    }

    @Synchronized
    private fun asked() {
        info.asked()
        infoCancel?.invoke()
        infoCancel = timer.after(INFO_REPLY_WAIT_MS) { overdue() }
    }

    private fun overdue() {
        val missed =
            synchronized(this) {
                infoCancel = null
                info.overdue(clock())
            }
        if (missed) actions.note(NO_INFO_REPLY)
    }

    /** The device-info reply arrived (spec B-11). */
    @Synchronized
    public fun infoReply() {
        info.answered()
        infoCancel?.invoke()
        infoCancel = null
    }

    public companion object {
        /** Spec B-20 / reference OH:70: one time sync every hour. */
        public const val TIME_SYNC_MS: Long = 3_600_000L

        /** Spec B-11 / reference OH:47-48: the device-info reply wait. */
        public const val INFO_REPLY_WAIT_MS: Long = 3_000L

        /** The driver's line of each device-info request (`requestDeviceInfo`). */
        public const val INFO_ASKED: String = "G2: Requested device info (battery/version)"
        public const val NO_INFO_REPLY: String = "glasses: device info not answered in 3 s"
    }
}
