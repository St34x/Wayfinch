// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.content.Context
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.G2NativeAiWriter
import app.hudcompanion.glasses.gate.G2SettingsWriter
import app.hudcompanion.glasses.gate.G2WidgetPort
import app.hudcompanion.glasses.gate.NativeAiWriter
import app.hudcompanion.glasses.gate.SettingsWriter
import app.hudcompanion.glasses.gate.WidgetPort
import app.hudcompanion.glasses.page.G2PageDriver
import app.hudcompanion.glasses.page.PageDriver
import app.hudcompanion.glasses.port.G2NotificationWriter
import app.hudcompanion.glasses.port.NotificationWriter
import app.hudcompanion.glasses.text.pin.ArmPair

/**
 * The vendored driver behind [TextDriver]. The driver's own address store is seeded with the pair to connect under one
 * fixed search id, so its `connectByAddress` path connects without a scan result. The two GATT callbacks are read
 * from the driver's private fields (`GateInstallSourceTest` checks the names against the driver source). R8 would
 * rename them; nothing under `android/` minifies today, and a missing field fails closed (the constructor throws
 * after the gate and the veto are set, so nothing connects). Minify needs a `-keepclassmembers` rule for both first.
 */
@Suppress("TooManyFunctions") // reason: one function per TextDriver call (the port of the vendored driver)
internal class G2TextDriver(
    private val context: Context,
    private val permissionsGranted: () -> Boolean,
) : TextDriver {
    private val g2 = G2()

    override val page: PageDriver = G2PageDriver(g2)

    override val nativeAiWriter: NativeAiWriter = G2NativeAiWriter(g2)

    override val widget: WidgetPort = G2WidgetPort(g2)

    override val settings: SettingsWriter = G2SettingsWriter(g2)

    override val notifications: NotificationWriter = G2NotificationWriter(g2)

    override val callbacks: Set<BluetoothGattCallback> = setOf(callback(LEFT_CALLBACK), callback(RIGHT_CALLBACK))

    private fun callback(field: String): BluetoothGattCallback =
        G2::class.java
            .getDeclaredField(field)
            .apply { isAccessible = true }
            .get(g2) as BluetoothGattCallback

    override fun bondedPair(): ArmPair? {
        checkPermission()
        val (left, right) = bondedArms() ?: return null
        return ArmPair(left, right)
    }

    override fun connect(pair: ArmPair) {
        checkPermission()
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("$LEFT_KEY:$BONDED_ID", pair.left)
            .putString("$RIGHT_KEY:$BONDED_ID", pair.right)
            .apply()
        g2.connectById(BONDED_ID)
    }

    private fun checkPermission() {
        if (!permissionsGranted()) throw SecurityException("Nearby devices permission not granted")
    }

    // bondedPair() throws SecurityException before this when Nearby devices is not granted
    @SuppressLint("MissingPermission")
    private fun bondedArms(): Pair<String, String>? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        val arms = adapter.bondedDevices.filter { it.name.orEmpty().contains("G2") }
        val left = arms.firstOrNull { it.name.orEmpty().contains("_L_") }?.address
        val right = arms.firstOrNull { it.name.orEmpty().contains("_R_") }?.address
        return if (left != null && right != null) left to right else null
    }

    override fun stopScan() = g2.stopScan()

    override fun sendTextWall(text: String) = g2.sendTextWall(text)

    override fun clearDisplay() = g2.clearDisplay()

    override fun sendShutdown() = g2.sendShutdown()

    override fun disconnect() = g2.disconnect()

    @SuppressLint("MissingPermission")
    override fun bluetoothOn(): Boolean =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled ?: false

    /** Both arms' live clients, read from the driver's private fields (null when an arm has none). */
    @SuppressLint("MissingPermission")
    override fun priority(high: Boolean) {
        val wanted = if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        listOf(LEFT_GATT, RIGHT_GATT).forEach { field ->
            runCatching { gattOf(field)?.requestConnectionPriority(wanted) }
        }
    }

    override fun syncTime() = g2.syncTime()

    /** Spec B-15: the answer comes back through `onReadRemoteRssi` of the driver's callback (LinkHooks.rssi). */
    @SuppressLint("MissingPermission")
    override fun readRssi(left: Boolean) {
        runCatching { gattOf(if (left) LEFT_GATT else RIGHT_GATT)?.readRemoteRssi() }
    }

    private fun gattOf(field: String): BluetoothGatt? =
        runCatching {
            G2::class.java
                .getDeclaredField(field)
                .apply { isAccessible = true }
                .get(g2)
        }.getOrNull() as? BluetoothGatt

    private companion object {
        const val LEFT_GATT = "leftGatt"
        const val RIGHT_GATT = "rightGatt"
        const val BONDED_ID = "bonded"
        const val PREFS = "G2Prefs"
        const val LEFT_KEY = "g2_leftGlassAddress"
        const val RIGHT_KEY = "g2_rightGlassAddress"
        const val LEFT_CALLBACK = "leftGattCallback"
        const val RIGHT_CALLBACK = "rightGattCallback"
    }
}
