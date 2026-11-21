// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.sgcs.NotificationIds
import java.util.Locale

/** The seam between the vendored driver and our code: log lines and events go out, the app context comes in. */
object DriverHooks {
    @Suppress("TooManyFunctions") // one callback per event emitter of the vendored driver
    interface Listener {
        val context: Context

        /**
         * Whether [callback] is one of the GATT callbacks of the driver this listener belongs to. [GattConnect] refuses
         * every other callback: a scan result queued by an older driver instance must open no client once a newer
         * adapter owns the listener and has lowered the veto. The default owns no callback (fail closed): a listener
         * that forgets to override this connects nothing.
         */
        fun owns(callback: BluetoothGattCallback): Boolean = false

        /**
         * Whether the device at [address] (null when the device has none) may be connected: [GattConnect] asks before
         * every open, after the veto and [owns], and passes the address only. The default refuses every device (fail
         * closed); `G2GlassesText` admits the pinned pair.
         */
        fun admits(address: String?): Boolean = false

        fun log(message: String) {}

        /** A SecurityException from a connect inside the driver's callbacks (see [GattConnect]). */
        fun permissionMissing() {}

        /** [GattConnect] gave up on one connect: the app stops the scan, or the driver retries on every advert. */
        fun connectStopped() {}

        fun battery(
            level: Int,
            charging: Boolean,
        ) {}

        fun discovered(
            model: String,
            name: String,
        ) {}

        fun touch(
            model: String,
            gesture: String,
            timestamp: Long,
            source: Int?,
        ) {}

        /**
         * A sys event with a type the driver maps to no gesture (hold 9, release 10, ...), raw values, sent after the
         * driver's 250 ms debounce. The typed path for these events: never derive a gesture from [log] text.
         */
        fun sysEvent(
            type: Int,
            source: Int?,
            timestamp: Long,
        ) {}

        fun accel(
            x: Float,
            y: Float,
            z: Float,
            timestamp: Long,
        ) {}

        fun miniapp(packageName: String) {}

        fun pairFailure(error: String) {}

        fun rgbResponse(
            requestId: String,
            success: Boolean,
            error: String?,
        ) {}

        fun typed(
            type: String,
            body: Map<String, Any>,
        ) {}

        /** T1.450 link events, sent by [LinkHooks]: a keep-alive went to the left (true) or the right arm. */
        fun keepAliveSent(left: Boolean) {}

        /** The keep-alive echo of arm "L" or "R". */
        fun keepAliveEcho(side: String) {}

        /** Both arms answered auth (secAuth = true): the only CONNECTED signal. */
        fun linkAuthenticated() {}

        /** An arm answered auth with secAuth = false. */
        fun authRefused(side: String) {}

        /** One arm's link dropped ("LEFT" / "RIGHT"); the other arm's client is kept. */
        fun armDropped(
            side: String,
            status: Int,
        ) {}

        /** Spec B-18: a write to arm "LEFT" / "RIGHT" completed with GATT [status]; once per packet: keep it cheap. */
        fun frameOut(
            side: String,
            status: Int,
        ) {}

        /** Spec B-18: a notification of arm "LEFT" / "RIGHT" arrived; called per notification, keep it cheap. */
        fun frameIn(side: String) {}

        /** Spec B-15: the RSSI of arm "LEFT" / "RIGHT" (dBm), read with each keep-alive. */
        fun rssi(
            side: String,
            value: Int,
        ) {}

        /** Spec B-11: the device-info reply (battery, firmware versions) arrived. */
        fun deviceInfo() {}

        /** T1.462: the display settings of a read reply or a silent push ([DeviceSettings]; hunks H16, H17). */
        fun deviceSettings(settings: DeviceSettings) {}
    }

    /** Decides per frame whether it may reach the glasses; [serviceId] is unsigned (0..255). */
    fun interface FrameGate {
        fun allow(
            serviceId: Int,
            payload: ByteArray,
        ): Boolean
    }

    /** Takes the payload of every inbound `0x07` (Even AI) frame, raw, from the vendored driver (hunk H6). */
    fun interface NativeAiSink {
        fun accept(payload: ByteArray)

        /** The same with the arm ("L" / "R", [UNKNOWN_ARM] when the driver did not say) it came from (hunk H7). */
        fun accept(
            payload: ByteArray,
            arm: String,
        ) = accept(payload)
    }

    /** The arm of a frame or packet when the driver did not name one. */
    const val UNKNOWN_ARM = "?"

    /** T1.458 probe services handed to [probe]: 0x0D, 0x01, 0x04, 0x0E, 0x81 and 0x09 (glasses-mirror.md section 7). */
    @Suppress("MagicNumber") // service ids of the G2 wire protocol, named in the comment above
    val PROBE_SERVICES: Set<Int> = setOf(0x0D, 0x01, 0x04, 0x0E, 0x81, 0x09)

    /** Takes every inbound frame of the [PROBE_SERVICES] (service id unsigned, arm "L" / "R"); read only (hunk H9). */
    fun interface ProbeSink {
        fun frame(
            serviceId: Int,
            payload: ByteArray,
            arm: String,
        )
    }

    /** Null (default) drops every probe frame; the app installs one, like [mic]. */
    @Volatile var probe: ProbeSink? = null

    /**
     * Takes every inbound `0x81` payload, raw, from [LinkHooks.inbound] before the driver's own handler (which names
     * the service EVEN_HUB_CTRL and only logs it): the charging case's caseInfo pushes arrive here. Read only.
     */
    fun interface CaseSink {
        fun accept(payload: ByteArray)
    }

    /** Null (default) drops every `0x81` payload; the app installs one, like [probe]. */
    @Volatile var case: CaseSink? = null

    @Volatile var listener: Listener? = null

    /** Null (default) drops every inbound `0x07` payload; the app installs one, like [gate]. */
    @Volatile var nativeAi: NativeAiSink? = null

    /** Takes every LC3 mic packet the driver reads (after its own trailer cut and duplicate check), raw (T1.443). */
    fun interface MicSink {
        fun packet(data: ByteArray)

        /** The same with the arm ("L" / "R", [UNKNOWN_ARM] when the driver did not say) it came from (hunk H8b). */
        fun packet(
            data: ByteArray,
            arm: String,
        ) = packet(data)

        /** The driver dropped a packet of [arm] that repeats that arm's last counter (hunk H10). Counted only. */
        fun duplicate(arm: String) = Unit

        /** Every packet of [arm] before the duplicate check: its trailer counter, -1 without one (hunk H10). */
        fun raw(
            arm: String,
            counter: Int,
        ) = Unit
    }

    /** Null (default) drops every mic packet; the app installs one, like [nativeAi]. */
    @Volatile var mic: MicSink? = null

    private val micArmOfThread = ThreadLocal.withInitial { UNKNOWN_ARM }

    /**
     * The arm of the mic packet the driver hands over now on this thread (hunk H8b sets it right before the shim call,
     * on the same Bluetooth callback thread; each arm's callbacks may run on their own thread, hence per thread).
     */
    var micArm: String
        get() = micArmOfThread.get()
        set(value) = micArmOfThread.set(value)

    /**
     * Called by the host shim `DeviceManager.handleGlassesMicData`: the packet goes to [mic] with [micArm]; a sink that
     * throws loses that packet only (a `VirtualMachineError` goes on), as [Bridge.sendEvenAi] does for `0x07`.
     */
    @Suppress("TooGenericExceptionCaught") // a sink problem is never worth a crashed notify handler
    fun micPacket(data: ByteArray) {
        try {
            mic?.packet(data, micArm)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the packet is lost, the driver goes on
        }
    }

    /** Hunk H8a: the driver's duplicate drop of [arm], counted by [mic]; a sink that throws loses the count. */
    @Suppress("TooGenericExceptionCaught") // a counter is never worth a crashed notify handler
    fun micDuplicate(arm: String) {
        try {
            mic?.duplicate(arm)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the count is lost, the driver goes on
        }
    }

    /** Byte 204 of the 205-byte mic packet is its counter, 0..255 (open-g2-hub `mic_audio.dart:9`, Faceclaw framer). */
    private const val MIC_COUNTER_AT: Int = 204

    private const val NO_COUNTER = -1

    /** The last counter of each arm (each arm's callbacks may come on their own Bluetooth thread: guarded by it). */
    private val micCounters = HashMap<String, Int>()

    /**
     * Hunk H10 (T1.461): whether the packet [data] (the whole notification, trailer included) of [arm] is new. A packet
     * that repeats the counter of the same arm's previous packet is a duplicate ([micDuplicate]); both arms may send
     * the same packet, and that is kept here: the app's mic tap picks one arm. A packet without a trailer is never a
     * duplicate. [mic] hears every packet's arm and counter first ([MicSink.raw]); a sink that throws loses the count.
     */
    @Suppress("TooGenericExceptionCaught") // a counter is never worth a crashed notify handler
    fun micFresh(
        arm: String,
        data: ByteArray,
    ): Boolean {
        val counter = if (data.size > MIC_COUNTER_AT) data[MIC_COUNTER_AT].toInt() and UNSIGNED_BYTE else NO_COUNTER
        try {
            mic?.raw(arm, counter)
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the count is lost, the driver goes on
        }
        val repeat = counter != NO_COUNTER && synchronized(micCounters) { micCounters.put(arm, counter) == counter }
        if (repeat) micDuplicate(arm)
        return !repeat
    }

    /** Fail closed: until the app installs a gate nothing is allowed. */
    @Volatile var gate: FrameGate = FrameGate { _, _ -> false }

    /**
     * The one persisted integer behind the notification `msg_id`s: the highest id reserved so far, 0 when nothing was
     * ever reserved (a new install). [write] must be durable before it returns: the driver issues ids up to the
     * written value only after it, so an id is never issued twice (also across app restarts and crashes).
     */
    interface MsgIdStore {
        fun read(): Int

        fun write(value: Int)
    }

    /** Null (default): no msg_id is issued and every notification transfer fails (no reuse after a restart). */
    @Volatile var msgIdStore: MsgIdStore? = null

    /**
     * The `msg_id` the driver sends for the phone notification [key] (issued now when the key has none; the driver's
     * own send then reads the same id); null when no id can be issued ([msgIdStore] missing, invalid or exhausted).
     */
    fun notificationId(key: String): Int? =
        try {
            NotificationIds().forPhoneId(key)
        } catch (_: IllegalStateException) {
            null
        }

    /** Android removed the notification [key]: its id-map entry is released (nothing goes to the glasses). */
    fun forgetNotification(key: String) = NotificationIds().forget(key)

    /** Every id-map entry is released (master off, an app off, access withdrawn, revocation). */
    fun forgetNotifications() = NotificationIds().forgetAll()

    @Volatile var connectMode: ConnectMode = ConnectMode.AUTO

    /**
     * Spec B-34: the next opens of [GattConnect] are background connects (`autoConnect = true`, LE transport): the
     * platform connects when an arm advertises, with no time limit. The app's reconnect policy raises it for its
     * "waiting for glasses" attempt and lowers it for every other attempt; false = a direct connect (upstream's value).
     */
    @Volatile var autoConnect: Boolean = false

    /** The overload [GattConnect] tried last (NEW or LEGACY, never AUTO); null before the first connect. */
    @Volatile var connectApiUsed: ConnectMode? = null

    /**
     * Process-wide connect veto. Raised by every `disconnect()` of the driver and by a new `G2GlassesText` before it
     * builds its driver, lowered by `connectById` (which the adapter calls only while it owns [listener]): a scan
     * result queued before the final Disconnect then opens no GATT client. One flag for the process, not one per
     * driver instance; [Listener.owns] keeps the callbacks of an older driver out once the flag is down.
     */
    @Volatile var linkClosed: Boolean = false

    private const val UNSIGNED_BYTE = 0xFF

    /** Called by the vendored `buildPackets` before any packet exists; false = build nothing. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // a failing gate denies; VM errors go on
    fun frameGate(
        serviceId: Byte,
        payload: ByteArray,
    ): Boolean {
        val id = serviceId.toInt() and UNSIGNED_BYTE
        val allowed =
            try {
                gate.allow(id, payload)
            } catch (e: VirtualMachineError) {
                throw e
            } catch (e: Throwable) {
                false
            }
        if (!allowed) {
            Bridge.log(String.format(Locale.ROOT, "G2: gate dropped frame svc=0x%02X bytes=%d", id, payload.size))
        }
        return allowed
    }
}

/** Which `connectGatt` overload [GattConnect] uses. AUTO = NEW, falling back to LEGACY when NEW throws. */
enum class ConnectMode { AUTO, NEW, LEGACY }
