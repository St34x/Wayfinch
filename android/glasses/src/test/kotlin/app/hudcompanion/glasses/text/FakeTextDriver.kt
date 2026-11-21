// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCallback
import android.content.Context
import android.content.ContextWrapper
import app.hudcompanion.g2driver.ConnectMode
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.GattConnect
import app.hudcompanion.glasses.InitialHooks
import app.hudcompanion.glasses.gate.NativeAiWriter
import app.hudcompanion.glasses.page.FakePageDriver
import app.hudcompanion.glasses.page.PageDriver
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** A driver that records its calls (thread and veto flag at that moment) and moves the veto as the real one does. */
internal class FakeTextDriver : TextDriver {
    class Event(
        val name: String,
        val thread: String,
        val linkClosed: Boolean,
    )

    val events = CopyOnWriteArrayList<Event>()
    val linkClosedAtBuild: Boolean = DriverHooks.linkClosed
    val gateAtBuild: DriverHooks.FrameGate = DriverHooks.gate
    override val callbacks: Set<BluetoothGattCallback> = setOf(callback(), callback())
    val pageDriver = FakePageDriver()
    override val page: PageDriver = pageDriver
    var bonded = true

    /** The `0x07` payloads handed to the driver (a copy of each), the arrays themselves, and whether a write fails. */
    val nativeAiFrames = CopyOnWriteArrayList<ByteArray>()
    val nativeAiArrays = CopyOnWriteArrayList<ByteArray>()
    var nativeAiFails = false
    override val nativeAiWriter: NativeAiWriter =
        NativeAiWriter {
            check(!nativeAiFails) { "write failed" }
            nativeAiArrays += it
            nativeAiFrames += it.copyOf()
            note("sendNativeAi")
        }

    private fun callback() = object : BluetoothGattCallback() {}

    private fun note(name: String) {
        events += Event(name, Thread.currentThread().name, DriverHooks.linkClosed)
    }

    fun names(): List<String> = events.map { it.name }

    /** As `G2.connectById`: the veto goes down for whoever calls it. */
    override fun bondedPair(): ArmPair? = if (bonded) TestHooks.bondedPair else null

    /** Runs inside [connect] before the veto goes down, and right after it (where `startScan` opens a client). */
    var beforeLower: () -> Unit = {}
    var afterLower: () -> Unit = {}

    override fun connect(pair: ArmPair) {
        note("connectBonded")
        connectedTo = pair
        beforeLower()
        DriverHooks.linkClosed = false
        afterLower()
    }

    var connectedTo: ArmPair? = null

    override fun stopScan() = note("stopScan")

    override fun sendTextWall(text: String) = note("sendTextWall:$text")

    override fun clearDisplay() = note("clearDisplay")

    /** The real `sendShutdown` also disconnects; here the adapter's own `disconnect` call is the one that shows. */
    override fun sendShutdown() = note("sendShutdown")

    /** As `G2.disconnect`: the veto goes up. */
    override fun disconnect() {
        note("disconnect")
        DriverHooks.linkClosed = true
    }

    /** What a queued scan result of the driver does: one connect through the shim; true if it reached the open. */
    fun scanResult(callback: BluetoothGattCallback): Boolean {
        DriverHooks.connectApiUsed = null
        GattConnect.connect(TestHooks.device, ContextWrapper(null), callback)
        return DriverHooks.connectApiUsed != null
    }

    fun ownCallback(): BluetoothGattCallback = callbacks.first()

    /**
     * Control of the owner check: the own callback gets past the veto and the owner check to the address check, which
     * refuses the placeholder device (the unit-test android.jar gives it no address).
     */
    fun reachesPinCheck(): Boolean = !scanResult(ownCallback()) && TestHooks.logLines.lastOrNull() == PIN_REFUSAL

    /** Refused by the veto or the owner check (the veto line), not only later by the pin check. */
    fun refusedAtOwnerCheck(callback: BluetoothGattCallback): Boolean =
        !scanResult(callback) && TestHooks.logLines.lastOrNull() == VETO

    companion object {
        const val PIN_REFUSAL = "G2: connect refused, the device is not the pinned pair"
        const val VETO = "G2: connect vetoed, the app is closing the link"
    }
}

/** Shared state of the tests: the process-wide hooks, the placeholder device, the "main looper" executor. */
internal object TestHooks {
    val device: BluetoothDevice =
        BluetoothDevice::class.java
            .getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()
    val context: Context = ContextWrapper(null)
    val direct = Executor { it.run() }
    val bondedPair = ArmPair("C0:00:00:00:00:01", "C0:00:00:00:00:02")

    /** Every line the adapters of a test sent to their log port, masked. */
    val logLines = CopyOnWriteArrayList<String>()

    /**
     * The test adapter's ports; T1.457: the widget run's timer never fires here, so no widget push (real-time 2 s
     * later, on another thread) reaches a test that is not about it; the widget tests use [WidgetPeer].
     */
    fun links(pins: PinStore = MemoryPins()): Links =
        Links(pins, GlassesLog { logLines += it }, widgetTimer = LinkTimer { _, _ -> {} })

    /** The hooks of a fresh JVM: the driver's own gate default (captured, not a new lambda), no live adapter. */
    fun reset() {
        logLines.clear()
        app.hudcompanion.g2driver.LinkHooks.pageHeld = false // the latch of an earlier test's adapter
        app.hudcompanion.g2driver.LinkHooks.wake = null
        InitialHooks.restore()
        G2GlassesText.current = null
        DriverHooks.listener = null
        DriverHooks.linkClosed = false
        DriverHooks.connectApiUsed = null
        DriverHooks.connectMode = ConnectMode.AUTO
    }

    /** A single-thread executor whose thread is called "main-test". */
    fun mainThread(): ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "main-test") }

    /** Runs everything queued on [main] before this call. */
    fun drain(main: ExecutorService) {
        main.submit {}.get()
    }
}
