// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver

import android.content.Context

/** Event emitters used by the vendored driver; each forwards to the one [DriverHooks.listener] (none = dropped). */
@Suppress("TooManyFunctions") // one emitter per event call of the vendored driver
object Bridge {
    fun getContext(): Context = checkNotNull(DriverHooks.listener) { "no driver listener installed" }.context

    /** A listener whose `log` throws loses that line only: no caller of the driver sees it; VM errors go on. */
    @Suppress("TooGenericExceptionCaught") // a log line is never worth a failed connect or write
    fun log(message: String) {
        try {
            DriverHooks.listener?.log(message)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the line is lost, the caller goes on
        }
    }

    fun sendBatteryStatus(
        level: Int,
        charging: Boolean,
    ) {
        DriverHooks.listener?.battery(level, charging)
    }

    /**
     * Hunk H16: the fields of a settings read reply (`0x09` cmd 2, field 4) as the driver parsed them; tags 2, 18, 3,
     * 4, 14, the head-up tags 7 and 8 and the unread count tag 19 go to [DriverHooks.Listener.deviceSettings] when at
     * least one is known. A listener that throws loses the event (only a `VirtualMachineError` goes on), so the reply
     * handling goes on.
     */
    fun sendSettingsRead(fields: Map<Int, Any>) {
        settingsOf(fields)?.let(::sendSettings)
    }

    /** Hunk H17: the glasses' silent push (`0x09` cmd 3, field 5.2), [on] = silent mode on. */
    fun sendSilentPush(on: Boolean) {
        sendSettings(DeviceSettings(silent = on))
    }

    /**
     * The read-reply tags as [DeviceSettings]; null when the reply holds none of them. The glasses leave zero values
     * out, so for the head-up switch (tag 7), its angle (tag 8) and the unread count (tag 19, `unread_count`): in a
     * full snapshot (tag 1 `setting_type` = 1, the reply to the driver's basic read) an absent tag is off / 0; a
     * message without that tag 1 (the glasses' own push) leaves an absent tag unknown (null).
     */
    @Suppress("MagicNumber") // the field numbers of the read reply, named in the KDoc of sendSettingsRead
    fun settingsOf(fields: Map<Int, Any>): DeviceSettings? {
        val int = { tag: Int -> fields[tag] as? Int }
        val absent = if (int(1) == BASIC_SNAPSHOT) 0 else null
        val read =
            DeviceSettings(int(2), int(18)?.let { it != 0 }, int(3), int(4), int(14)?.let { it != 0 })
                .copy(headUp = (int(7) ?: absent)?.let { it != 0 }, headUpAngle = int(8) ?: absent)
                .copy(unread = int(19) ?: absent)
        return read.takeUnless { it == DeviceSettings() }
    }

    /** Tag 1 of a reply to the driver's basic read (`APP_REQUIRE_BASIC_SETTING`): a snapshot of every value. */
    private const val BASIC_SNAPSHOT = 1

    @Suppress("TooGenericExceptionCaught") // a listener problem is never worth a crashed notify handler
    private fun sendSettings(settings: DeviceSettings) {
        try {
            DriverHooks.listener?.deviceSettings(settings)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the event is lost, the driver goes on
        }
    }

    fun sendDiscoveredDevice(
        deviceModel: String,
        deviceName: String,
    ) {
        DriverHooks.listener?.discovered(deviceModel, deviceName)
    }

    fun sendTouchEvent(
        deviceModel: String,
        gestureName: String,
        timestamp: Long,
        source: Int? = null,
    ) {
        DriverHooks.listener?.touch(deviceModel, gestureName, timestamp, source)
    }

    /** A sys event the driver maps to no gesture (hunk H5, after its 250 ms debounce); a null type is dropped. */
    fun sendSysEvent(
        type: Int?,
        source: Int?,
        timestamp: Long,
    ) {
        if (type != null) DriverHooks.listener?.sysEvent(type, source, timestamp)
    }

    private val nativeAiArmOfThread = ThreadLocal.withInitial { DriverHooks.UNKNOWN_ARM }

    /**
     * The arm ("L" / "R") of the `0x07` frame the driver handles now on this thread (hunk H7 sets it right before
     * `handleEvenAIResponse`, on the same thread); [sendEvenAi] hands it to the sink with the payload.
     */
    var evenAiArm: String
        get() = nativeAiArmOfThread.get()
        set(value) = nativeAiArmOfThread.set(value)

    /** An inbound `0x07` payload (hunk H6): to the installed [DriverHooks.NativeAiSink]; a throwing sink loses it. */
    @Suppress("TooGenericExceptionCaught") // a decode problem is never worth a crashed notify handler
    fun sendEvenAi(payload: ByteArray) {
        try {
            DriverHooks.nativeAi?.accept(payload, evenAiArm)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the frame is lost, the driver goes on
        }
    }

    fun sendAccelEvent(
        x: Float,
        y: Float,
        z: Float,
        timestamp: Long,
    ) {
        DriverHooks.listener?.accel(x, y, z, timestamp)
    }

    fun sendMiniappSelected(packageName: String) {
        DriverHooks.listener?.miniapp(packageName)
    }

    fun sendPairFailureEvent(error: String) {
        DriverHooks.listener?.pairFailure(error)
    }

    fun sendRgbLedControlResponse(
        requestId: String,
        success: Boolean,
        error: String?,
    ) {
        DriverHooks.listener?.rgbResponse(requestId, success, error)
    }

    fun sendTypedMessage(
        type: String,
        body: Map<String, Any>,
    ) {
        DriverHooks.listener?.typed(type, body)
    }
}
