// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceSettings
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.CaseInfoDecode
import app.hudcompanion.glasses.gate.NativeAiRow
import app.hudcompanion.glasses.port.CaseInfo
import app.hudcompanion.glasses.port.GlassesNotifications
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.glasses.text.link.LinkSupervisor
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * The driver events of [G2GlassesText] that only pass a value on, split out of `G2GlassesText.kt` (400-line file
 * limit; Q08 integration): the T1.450 link upkeep (auth refusal, keep-alive and its echo, one arm's drop, per-arm frame
 * stamps, RSSI, the device-info reply) to the adapter's [LinkSupervisor]; battery, touch and system events to the port.
 * Each goes on only while [isOwner] says the hooks are still this adapter's.
 */
@Suppress("TooManyFunctions") // reason: one override per forwarded DriverHooks.Listener event
internal abstract class ForwardingHooks : DriverHooks.Listener {
    /** Whether the driver hooks are this adapter's (not released, not replaced by a newer adapter). */
    protected abstract fun isOwner(): Boolean

    /** The adapter's link supervisor, read at each event (the adapter builds it after its hooks). */
    protected abstract val supervisor: LinkSupervisor

    /** The glasses port built on the adapter, if any. */
    protected abstract val port: DriverEvents?

    /** One line into the adapter's masked log. */
    protected abstract fun line(text: String)

    /** `svc:cmd` of the last frame the gate let through, named by a failed write's line (T1.458). */
    @Volatile private var lastAllowed = "none"

    /**
     * T1.460: the command of the last `0x07` frame the gate let through whose write has not reported yet; the next
     * write report (arm and GATT status) is that frame's, unless another frame passed the gate in between (then null:
     * that report cannot be told apart). The driver writes `0x07` as one packet to one arm (`sendToGlasses`).
     */
    private val aiWrite = AtomicReference<Int?>(null)

    /** A frame the gate let through (after its decision line): kept for [frameOut], then told to the port. */
    fun frameAllowed(
        serviceId: Int,
        command: Int,
    ) {
        lastAllowed = "0x%02X:%d".format(Locale.ROOT, serviceId, command)
        aiWrite.set(command.takeIf { serviceId == NativeAiRow.SERVICE })
        port?.frameAllowed(serviceId, command)
    }

    override fun authRefused(side: String) {
        if (isOwner()) supervisor.authRefused()
    }

    // T1.458: one content-free line per failed GATT write; the keep-alive, its echo and an arm drop are the
    // supervisor's `keepalive` / `arm_drop` events (same owner check, written there with the echo's latency)
    override fun keepAliveSent(left: Boolean) {
        if (isOwner()) supervisor.keepAliveSent(left)
    }

    override fun keepAliveEcho(side: String) {
        if (isOwner()) supervisor.echo(side)
    }

    override fun armDropped(
        side: String,
        status: Int,
    ) {
        if (isOwner()) supervisor.armDropped(side, status)
    }

    // T1.450 spec B-18 / B-15 / B-11: per-arm frame stamps, RSSI, the device-info reply (drop record, reply wait)
    override fun frameOut(
        side: String,
        status: Int,
    ) {
        if (!isOwner()) return
        aiWrite.getAndSet(null)?.let { line("nativeai: out cmd=$it arm=$side status=$status") }
        if (status != 0) line("link: write_fail arm=$side status=$status last_allowed=$lastAllowed")
        supervisor.upkeep.stamps.sent(side, status)
    }

    override fun frameIn(side: String) {
        if (isOwner()) supervisor.upkeep.stamps.heard(side)
    }

    override fun rssi(
        side: String,
        value: Int,
    ) {
        if (isOwner()) supervisor.upkeep.stamps.rssi(side, value)
    }

    override fun deviceInfo() {
        if (isOwner()) supervisor.upkeep.infoReply()
    }

    override fun battery(
        level: Int,
        charging: Boolean,
    ) {
        if (isOwner()) {
            supervisor.battery = level
            port?.battery(level, charging)
        }
    }

    override fun touch(
        model: String,
        gesture: String,
        timestamp: Long,
        source: Int?,
    ) {
        if (isOwner()) port?.touch(gesture, source)
    }

    // T1.462: the settings read reply and the silent push, raw values, to the port; one line each (the read-back of
    // a write shows here, `-` = not in that message; HEADUP-DRV: the head-up switch and angle, `-` = unknown;
    // NOTIF-COUNT: the glasses' unread count, the number only)
    override fun deviceSettings(settings: DeviceSettings) {
        if (!isOwner()) return
        line(settingsLine(settings))
        settings.run {
            port?.deviceSettings(GlassesSettings(level, auto, height, distance, silent, headUp, headUpAngle, unread))
        }
    }

    override fun sysEvent(
        type: Int,
        source: Int?,
        timestamp: Long,
    ) {
        if (isOwner()) port?.sysEvent(type, source)?.let(::line)
    }

    /** The notification path of the process while it is attached to this adapter; its delivery events go there. */
    @Volatile var deliveries: GlassesNotifications? = null

    /** The driver's typed events: only the notification delivery (key, status, reason) is read, nothing is logged. */
    override fun typed(
        type: String,
        body: Map<String, Any>,
    ) {
        if (!isOwner() || type != DELIVERY) return
        val key = body["notificationId"] as? String ?: return
        val status = (body["status"] as? String).orEmpty()
        deliveries?.delivered(key, status, (body["reason"] as? String).orEmpty())
        if (status == DELIVERED) port?.notificationDelivered() // NOTIF-COUNT: the glasses' count changed
    }

    /**
     * A caseInfo the `0x81` sink decoded ([app.hudcompanion.glasses.gate.CaseInbound]): one content-free line and the
     * port's event, only while this adapter owns the driver.
     */
    fun caseInfo(info: CaseInfo) {
        if (!isOwner()) return
        line(CaseInfoDecode.line(info))
        port?.caseInfo(info)
    }

    /**
     * Base D-7: the driver logs [WAKE_WORD_OFF] right after it built its "Hey Even" off frame (`0x07:10`), whether the
     * gate let that frame pass or not, and the gate denies it by name, so the line claimed a switch-off that never
     * happened. It stays only when that frame was the last one the gate let through; otherwise [WAKE_WORD_HELD] says
     * what happened. Every other line is returned unchanged.
     */
    fun honest(text: String): String =
        if (text == WAKE_WORD_OFF && lastAllowed != WAKE_WORD_FRAME) WAKE_WORD_HELD else text

    companion object {
        /** The driver's line after its connect-time "Hey Even" off frame (`G2.kt` `runAuthSequence`). */
        const val WAKE_WORD_OFF = "G2: Disabled Hey Even wakeword"

        /** Our line for it when the gate held the frame (no colon after the prefix: the log mask keeps it whole). */
        const val WAKE_WORD_HELD =
            "G2: Hey Even switch-off held by the gate (DENY svc=0x07 cmd=10), wake word unchanged"

        private const val WAKE_WORD_FRAME = "0x07:10"
    }
}

/** The driver's typed event of a finished notification transfer (`Bridge.sendTypedMessage`). */
private const val DELIVERY = "native_notification_delivery"

/** The one `settings: read` line of a read reply or a push: raw values, `-` = not in that message. */
private fun settingsLine(settings: DeviceSettings): String =
    settings.run {
        "settings: read brightness=${level ?: "-"} auto=${auto ?: "-"} height=${height ?: "-"} " +
            "distance=${distance ?: "-"} silent=${silent ?: "-"} headup=${headUp ?: "-"} " +
            "angle=${headUpAngle ?: "-"} unread=${unread ?: "-"}"
    }

/** The status word of a delivery the glasses took (`GlassesNotifications` reads the same word). */
private const val DELIVERED = "delivered"
