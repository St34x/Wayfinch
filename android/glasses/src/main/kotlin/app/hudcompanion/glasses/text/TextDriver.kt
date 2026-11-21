// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothGattCallback
import app.hudcompanion.glasses.gate.NativeAiWriter
import app.hudcompanion.glasses.gate.SettingsWriter
import app.hudcompanion.glasses.gate.WidgetPort
import app.hudcompanion.glasses.page.PageDriver
import app.hudcompanion.glasses.port.NotificationWriter
import app.hudcompanion.glasses.text.pin.ArmPair

/** What [G2GlassesText] needs from the vendored driver; [G2TextDriver] is the real one, tests use a fake. */
@Suppress("TooManyFunctions") // reason: one function per driver call the adapter makes (port of the vendored driver)
internal interface TextDriver {
    /** The two GATT callbacks of this driver instance: the only ones the connect shim lets open a client. */
    val callbacks: Set<BluetoothGattCallback>

    /** The page calls of the same driver instance (`port/G2GlassesPort` builds its `G2Page` on it). */
    val page: PageDriver

    /** The bonded G2 arms; null = no bonded pair. Throws SecurityException without permission. */
    fun bondedPair(): ArmPair?

    /** Starts the connect to [pair]. Throws SecurityException without permission. */
    fun connect(pair: ArmPair)

    fun stopScan()

    fun sendTextWall(text: String)

    fun clearDisplay()

    fun sendShutdown()

    /** The write side of the driver's Even AI path (`0x07`); null = the driver has none, so no frame can be sent. */
    val nativeAiWriter: NativeAiWriter? get() = null

    /** T1.457: the driver's widget seam (one arm, through its gate); null = none, the widget run sends nothing. */
    val widget: WidgetPort? get() = null

    /** T1.462: the display-settings writes (`0x09:1`, through the gate); null = none can be sent. */
    val settings: SettingsWriter? get() = null

    /** The notification calls (`0x04`, `0xC4`/`0xC5`, through the gate); null = none can be sent. */
    val notifications: NotificationWriter? get() = null

    fun disconnect()

    /** T1.450: false when the phone's Bluetooth is off (the connect then fails at once instead of hanging). */
    fun bluetoothOn(): Boolean = true

    /** T1.450: HIGH connection priority on both arms ([high]) or BALANCED. */
    fun priority(high: Boolean) {}

    /** Spec B-20: one time sync (0x80:128) to both arms. */
    fun syncTime() {}

    /** Spec B-15: one RSSI read of the left ([left]) or right arm. */
    fun readRssi(left: Boolean) {}
}
