// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
@file:Suppress("TooGenericExceptionCaught", "InstanceOfCheckForException") // scan callback: only VM errors leave

package app.hudcompanion.g2driver

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattConnectionSettings
import android.content.Context

/**
 * The `connectGatt` call sites of the vendored driver go through here. NEW is the overload taking
 * `BluetoothGattConnectionSettings`; LEGACY is the one deprecated in API 37 that the upstream code used.
 * [DriverHooks.connectMode] picks one; AUTO tries NEW and falls back to LEGACY when NEW throws (a SecurityException
 * never falls back). Callbacks run inline on the Bluetooth thread, as with LEGACY.
 *
 * The driver calls this from its scan callback on the main thread, so nothing may be thrown out of [connect]: any
 * failure is logged as a stop line (exception type only, never its message, which can hold an address) and [connect]
 * returns null; a SecurityException also tells the listener the permission is missing. Every stop also calls
 * [DriverHooks.Listener.connectStopped]: the scan callback would otherwise run the whole try again on every advert of
 * that arm, so the app stops the scan on the first stop of an attempt.
 *
 * Before every open the connect is vetoed when no listener is installed, when [DriverHooks.linkClosed] is up or when
 * the listener does not own [callback] ([DriverHooks.Listener.owns]): a scan result queued on the main looper before
 * the final Disconnect still runs after it and would open one client to an arm that nothing owns any more, and a
 * result of an older driver instance must open none once a newer adapter has lowered the veto. A veto opens nothing,
 * returns null, logs one fixed line and is not a stop. After the veto, a device the listener does not admit
 * ([DriverHooks.Listener.admits]: the pinned pair) is refused the same way, with its own fixed line. The listener gets
 * the device's address only, read here at one place: an advert's name and serial never reach the check.
 */
object GattConnect {
    private const val CLOSING = "G2: connect vetoed, the app is closing the link"
    private const val NOT_PINNED = "G2: connect refused, the device is not the pinned pair"
    internal const val AUTO_LINE = "G2: connect in the background (autoConnect=true, LE)"

    /**
     * The address seam: the one read of a device's address, whose result is all [DriverHooks.Listener.admits] gets.
     * Assigned only by this module's tests (the unit-test android.jar here throws from `BluetoothDevice.getAddress`).
     */
    internal var addressOf: (BluetoothDevice) -> String? = { it.address }

    fun connect(
        device: BluetoothDevice,
        context: Context,
        callback: BluetoothGattCallback,
    ): BluetoothGatt? =
        try {
            if (vetoed(device, callback)) null else open(device, context, callback)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            stop(e)
        }

    private fun vetoed(
        device: BluetoothDevice,
        callback: BluetoothGattCallback,
    ): Boolean {
        val listener = DriverHooks.listener
        val reason =
            when {
                listener == null || DriverHooks.linkClosed || !owns(listener, callback) -> CLOSING
                !admits(listener, device) -> NOT_PINNED
                else -> null
            }
        reason?.let { Bridge.log(it) }
        return reason != null
    }

    /** By the device's address only. A listener (or an address read) that throws admits nothing; VM errors go on. */
    private fun admits(
        listener: DriverHooks.Listener?,
        device: BluetoothDevice,
    ): Boolean =
        try {
            listener?.admits(addressOf(device)) == true
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            false
        }

    /** A listener that throws does not own the callback (fail closed); VM errors go on. */
    private fun owns(
        listener: DriverHooks.Listener,
        callback: BluetoothGattCallback,
    ): Boolean =
        try {
            listener.owns(callback)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            false
        }

    internal fun stop(e: Throwable): BluetoothGatt? {
        val permission = e is SecurityException
        val note = if (permission) ", Nearby devices permission needed" else ""
        Bridge.log("G2: connect stop mode=${DriverHooks.connectMode} ${e.javaClass.simpleName}$note, no fallback")
        if (permission) tell { DriverHooks.listener?.permissionMissing() }
        tell { DriverHooks.listener?.connectStopped() }
        return null
    }

    /** One listener hook: a throwing listener is logged by type only and must not end [connect]; VM errors go on. */
    private fun tell(hook: () -> Unit) {
        try {
            hook()
        } catch (hookError: Throwable) {
            if (hookError is VirtualMachineError) throw hookError
            Bridge.log("G2: connect stop hook failed ${hookError.javaClass.simpleName}")
        }
    }

    // BLUETOOTH_CONNECT is requested by the app before any connect; connect() logs a SecurityException as a stop
    @SuppressLint("MissingPermission")
    private fun open(
        device: BluetoothDevice,
        context: Context,
        callback: BluetoothGattCallback,
    ): BluetoothGatt? {
        val mode = DriverHooks.connectMode
        val auto = DriverHooks.autoConnect // spec B-34: one value for both overloads of this open
        if (auto) Bridge.log(AUTO_LINE)
        if (mode != ConnectMode.LEGACY) {
            try {
                DriverHooks.connectApiUsed = ConnectMode.NEW
                val settings =
                    BluetoothGattConnectionSettings
                        .Builder()
                        .setAutoConnectEnabled(auto) // LEGACY passes the same value
                        .build() // spec B-06: no automatic MTU; the driver asks 512 itself after priority HIGH
                Bridge.log("G2: connect-api=NEW")
                return device.connectGatt(settings, Runnable::run, callback)
            } catch (e: Throwable) {
                if (e is SecurityException || e is VirtualMachineError || mode == ConnectMode.NEW) throw e
                Bridge.log("G2: connect-api=NEW failed (${e.javaClass.simpleName}), falling back to LEGACY")
            }
        }
        Bridge.log("G2: connect-api=LEGACY")
        DriverHooks.connectApiUsed = ConnectMode.LEGACY
        @Suppress("DEPRECATION") // the overload deprecated in API 37 is the LEGACY mode on purpose; spec B-04: LE only
        return device.connectGatt(context, auto, callback, BluetoothDevice.TRANSPORT_LE)
    }
}
