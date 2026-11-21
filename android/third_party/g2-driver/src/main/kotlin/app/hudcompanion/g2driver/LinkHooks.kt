// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.os.Handler
import android.os.HandlerThread

/**
 * The link-timing seam of the vendored driver (T1.450). The driver's two heartbeat timers post here, on one dedicated
 * thread, never on the main looper; the frame itself is still built on the main looper (one builder for the sync ids).
 * The page heartbeat (0xE0:12) goes out every [PAGE_HEARTBEAT_MS] only while one of our pages is up; the device
 * keep-alive (0x80:14) every [KEEPALIVE_MS] to the left arm, then [KEEPALIVE_RIGHT_LAG_MS] later to the right arm. The
 * typed link events (keep-alive sent, echo, both arms authenticated, an auth refused, one arm dropped) go to the
 * [DriverHooks.listener]; a listener that throws loses the event and the driver goes on (only a VM error goes on up).
 */
@Suppress("TooManyFunctions") // one seam per link event of the vendored driver
object LinkHooks {
    const val PAGE_HEARTBEAT_MS = 4_000L
    const val KEEPALIVE_MS = 60_000L
    const val KEEPALIVE_RIGHT_LAG_MS = 2_000L

    /** Counts skipped page heartbeats (our page up, link not booted); tests read it. */
    @Volatile var skippedBeats: Int = 0
        private set

    @Volatile private var thread: Handler? = null

    /** The dedicated timer thread, started on first use (the JVM tests' android.jar makes it a no-op). */
    private fun timers(): Handler =
        thread ?: synchronized(this) {
            thread ?: Handler(HandlerThread("G2-link-timers").apply { start() }.looper).also { thread = it }
        }

    /**
     * Base F2 #12: the app's timer for the keep-alive (a [KEEPALIVE_MS] post), one that also runs while the phone's CPU
     * sleeps (the thread above runs on uptime, which stops in deep sleep); it returns the cancel of that one post.
     * Null (the default): the keep-alive stays on the thread above. Every other post stays on the thread.
     */
    @Volatile var wake: ((Long, Runnable) -> () -> Unit)? = null

    private val wakeCancels = java.util.concurrent.ConcurrentHashMap<Runnable, () -> Unit>()

    fun post(
        work: Runnable,
        delayMs: Long,
    ) {
        val alarm = wake?.takeIf { delayMs == KEEPALIVE_MS }
        if (alarm == null) {
            timers().postDelayed(work, delayMs)
            return
        }
        wakeCancels.put(work, alarm(delayMs, work))?.invoke() // one pending keep-alive per runnable
    }

    fun cancel(work: Runnable) {
        wakeCancels.remove(work)?.invoke()
        thread?.removeCallbacks(work) // no thread yet: nothing was posted on it
    }

    /**
     * True while the app holds every page frame on the phone (its screen latch released: the vendor dashboard owns the
     * screen, base F5). Then no page heartbeat is built, whatever the driver's `pageCreated` says (its dashboard-close
     * recovery sets it although the gate held the page create). Written by the app's latch at each take and release.
     */
    @Volatile var pageHeld: Boolean = false

    /**
     * Whether the page heartbeat goes out now: our page is up (and not held on the phone, [pageHeld]) and the link
     * booted; a skip with a page is logged.
     */
    fun pageBeat(
        booted: Boolean,
        pageUp: Boolean,
    ): Boolean {
        if (!pageUp || pageHeld) return false
        if (!booted) {
            skippedBeats++
            Bridge.log("G2: page heartbeat skipped: link not booted")
        }
        return booted
    }

    /**
     * T1.461 hunk H11: the app's Even AI window is open (set by the gate's native AI channel while the setting
     * `link.native_ai_page_beat` is on). While it is, the 0xE0:12 heartbeat `08 0C 10 m 72 02 08 00` also goes out with
     * no page of ours (open-g2-hub `glasses_session.dart:287-299` sends it from connect; Faceclaw only with its page).
     */
    @Volatile var aiWindow: Boolean = false

    /** Whether the window heartbeat goes out now: no page of ours (a page has its own beat), link up, window open. */
    fun windowBeat(
        booted: Boolean,
        pageUp: Boolean,
    ): Boolean = !pageUp && booted && aiWindow

    /** Whether the keep-alive goes to the arm now; a skip is logged, a send is told to the listener. */
    fun keepAlive(
        booted: Boolean,
        left: Boolean,
    ): Boolean {
        if (!booted) {
            Bridge.log("G2: keep-alive skipped: link not booted")
            return false
        }
        tell { it.keepAliveSent(left) }
        return true
    }

    private var keepAlives = 0

    /** Spec K-11: one battery read (0x09:2) every [BATTERY_EVERY]th keep-alive = every 5 min. */
    @Synchronized
    fun batteryDue(): Boolean = ++keepAlives % BATTERY_EVERY == 0

    const val BATTERY_EVERY = 5

    /** The service of the charging case's caseInfo (`GlassesCaseDataPackage`; the driver's EVEN_HUB_CTRL id). */
    const val CASE_SERVICE = 0x81

    /** The right arm's keep-alive, [KEEPALIVE_RIGHT_LAG_MS] after the left one. */
    fun later(work: Runnable) = post(work, KEEPALIVE_RIGHT_LAG_MS)

    /** A keep-alive echo (0x80:14 reply) from arm "L" or "R". */
    fun echo(side: String) = tell { it.keepAliveEcho(side) }

    /** Both arms answered auth with secAuth = true. */
    fun authenticated() = tell { it.linkAuthenticated() }

    /** An arm answered auth with secAuth = false. */
    fun authRefused(side: String) = tell { it.authRefused(side) }

    /** One arm's link dropped ("LEFT" / "RIGHT") with the GATT status of the callback. */
    fun armDropped(
        side: String,
        status: Int,
    ) = tell { it.armDropped(side, status) }

    /** Spec B-18: a write to arm LEFT / RIGHT completed with GATT [status] (the arm's `last_tx`). */
    fun wrote(
        side: String,
        status: Int,
    ) = tell { it.frameOut(side, status) }

    /** Spec B-18: a notification of arm LEFT / RIGHT arrived (the arm's `last_rx`; echoes included). */
    fun heard(side: String) = tell { it.frameIn(side) }

    /**
     * T1.458 probe, hunk H9: every decoded inbound frame of arm "L" / "R" passes here before the driver's own
     * handling; only the probe services reach [DriverHooks.probe] (read-only, no write, behaviour unchanged). A
     * throwing sink loses the frame's line only. A [CASE_SERVICE] payload also goes to [DriverHooks.case] first (the
     * driver's own `0x81` handler still runs after this call); a throwing case sink loses that payload only.
     */
    @Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException") // a throwing sink loses the line only
    fun inbound(
        serviceId: Byte,
        payload: ByteArray,
        side: String,
    ) {
        val sid = serviceId.toUByte().toInt()
        if (sid == CASE_SERVICE) caseFrame(payload)
        val sink = DriverHooks.probe ?: return
        if (sid !in DriverHooks.PROBE_SERVICES) return
        try {
            sink.frame(sid, payload, side)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Bridge.log("G2: probe sink failed ${e.javaClass.simpleName}")
        }
    }

    /** One `0x81` payload to [DriverHooks.case] (null = dropped); a throwing sink loses it (a VM error goes on). */
    @Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException") // a throwing sink loses the payload only
    private fun caseFrame(payload: ByteArray) {
        val sink = DriverHooks.case ?: return
        try {
            sink.accept(payload)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Bridge.log("G2: case sink failed ${e.javaClass.simpleName}")
        }
    }

    /** Spec B-15: the RSSI read of arm LEFT / RIGHT answered; a failed read (status != 0) is not told. */
    fun rssi(
        side: String,
        value: Int,
        status: Int,
    ) {
        if (status == BluetoothGatt.GATT_SUCCESS) tell { it.rssi(side, value) }
    }

    /** Spec B-11: the device-info reply (0x09, battery and firmware versions) arrived. */
    fun infoReply() = tell { it.deviceInfo() }

    /** Spec B-06: the MTU asked of every arm on connect (the firmware's minimum is 247). */
    const val MTU_REQUEST = 512

    /**
     * Spec B-06: connection priority HIGH is asked first, before the MTU (K7); returns [gatt] for the MTU request. A
     * refusal is logged and the connect goes on (the driver asks HIGH once more after the MTU request, as upstream).
     */
    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT is granted before any connect (the app checks it)
    fun highFirst(gatt: BluetoothGatt): BluetoothGatt {
        try {
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } catch (e: SecurityException) {
            Bridge.log("G2: requestConnectionPriority SecurityException: ${e.javaClass.simpleName}")
        }
        return gatt
    }

    @Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException") // a throwing listener loses the event only
    private fun tell(event: (DriverHooks.Listener) -> Unit) {
        val listener = DriverHooks.listener ?: return
        try {
            event(listener)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            Bridge.log("G2: link hook failed ${e.javaClass.simpleName}")
        }
    }
}
