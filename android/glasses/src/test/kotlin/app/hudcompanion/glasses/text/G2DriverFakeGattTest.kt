// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.GattConnect
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.InitialHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.glasses.gate.G2NativeAiWriter
import app.hudcompanion.glasses.gate.G2SettingsWriter
import app.hudcompanion.glasses.gate.G2WidgetPort
import app.hudcompanion.glasses.gate.NativeAiWriter
import app.hudcompanion.glasses.gate.SettingsWriter
import app.hudcompanion.glasses.gate.WidgetPort
import app.hudcompanion.glasses.page.G2PageDriver
import app.hudcompanion.glasses.page.PageDriver
import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** The GATT characteristic of the fake GATT: every value the driver hands to the client lands in [values]. */
private class RecordingCharacteristic :
    BluetoothGattCharacteristic(UUID.randomUUID(), PROPERTY_WRITE_NO_RESPONSE, PERMISSION_WRITE) {
    val values = CopyOnWriteArrayList<ByteArray>()

    @Suppress("OVERRIDE_DEPRECATION") // the vendored driver writes through this deprecated setter
    override fun setValue(value: ByteArray?): Boolean {
        values += checkNotNull(value).copyOf()
        return true
    }
}

/**
 * The real `G2` driver with a fake GATT: both clients are bare `BluetoothGatt` objects, both write characteristics
 * record. The unit-test android.jar returns defaults (`isReturnDefaultValues`), so the driver builds and runs; its
 * display scope runs inline instead of on the absent main looper. [connect] runs the driver's own `connectById` and its
 * auth sequence (the work of the GATT callbacks that a device would trigger).
 */
internal class DriverRig {
    private val left = RecordingCharacteristic()
    private val right = RecordingCharacteristic()
    val g2 = G2()

    init {
        setField("leftGatt", FakeAndroid.unsafeInstance(BluetoothGatt::class.java))
        setField("rightGatt", FakeAndroid.unsafeInstance(BluetoothGatt::class.java))
        setField("leftWriteChar", left)
        setField("rightWriteChar", right)
        setField("displayScope", CoroutineScope(Dispatchers.Unconfined + SupervisorJob()))
    }

    val callbacks: Set<BluetoothGattCallback> =
        setOf("leftGattCallback", "rightGattCallback").map { getField(it) as BluetoothGattCallback }.toSet()

    /**
     * False: [connect] leaves auth unanswered (the auth soft wait path); the driver's `Both sides initialized` line,
     * which a device's GATT callbacks would give, moves the adapter's link watch to its auth step first.
     */
    var answersAuth = true

    fun getField(name: String): Any? =
        G2::class.java
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .get(g2)

    /** Sets a private field of the driver, `private val`s included (a final-field write, see the KB entry). */
    fun setField(
        name: String,
        value: Any?,
    ) {
        G2::class.java
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .set(g2, value)
    }

    fun connect() {
        g2.connectById(SEARCH_ID)
        if (!answersAuth) DriverHooks.listener?.log(INITIALIZED)
        val method = G2::class.java.getDeclaredMethod("runAuthSequence", kotlin.coroutines.Continuation::class.java)
        method.isAccessible = true
        runBlocking { suspendCoroutineUninterceptedOrReturn<Any?> { method.invoke(g2, it) } }
        if (answersAuth) answerAuth()
    }

    /**
     * T1.450: the fake glasses answer auth on both arms (DevCfg cmd 4, AuthMgr secAuth = [ok]) through the driver's
     * own reply handler, as the arms' notifications would; with true the adapter becomes CONNECTED.
     */
    fun answerAuth(ok: Boolean = true) {
        val reply = byteArrayOf(0x08, 0x04, 0x1A, 0x02, 0x08, if (ok) 0x01 else 0x00)
        val handler =
            G2::class.java
                .getDeclaredMethod("handleDevSettingsResponse", ByteArray::class.java, String::class.java)
                .apply { isAccessible = true }
        listOf("L", "R").forEach { handler.invoke(g2, reply, it) }
    }

    /** Waits for the driver's BLE write thread to finish what is queued. */
    fun settle() {
        Thread.sleep(SETTLE_MS)
        (getField("bleWriteExecutor") as ExecutorService).submit {}.get()
    }

    /** (service id, field-1 command) of the first packet of every frame that reached the GATT, in order. */
    fun frames(): List<Pair<Int, Int>> =
        packets().filter { it[SERIAL] == 1.toByte() }.map { it[SERVICE].toInt().and(0xFF) to command(it) }

    fun packets(): List<ByteArray> = left.values + right.values

    /** The packets that reached the left ([left]) or the right arm, in order. */
    fun armPackets(left: Boolean): List<ByteArray> = (if (left) this.left else right).values.toList()

    private fun command(packet: ByteArray): Int {
        check(packet[PAYLOAD] == FIELD_ONE_TAG) { "a frame does not start with field 1" }
        var value = 0
        var shift = 0
        var at = PAYLOAD + 1
        while (packet[at].toInt() < 0) {
            value = value or (packet[at].toInt().and(0x7F) shl shift)
            shift += 7
            at++
        }
        return value or (packet[at].toInt() shl shift)
    }

    companion object {
        /** The search id [connect] gives the driver's `connectById`. */
        const val SEARCH_ID = "rig"
        private const val INITIALIZED = "G2: Both sides initialized, starting auth sequence"
        private const val SETTLE_MS = 400L
        private const val SERIAL = 5
        private const val SERVICE = 6
        private const val PAYLOAD = 8
        private const val FIELD_ONE_TAG: Byte = 0x08
    }
}

/** The driver rig behind [TextDriver], as [G2TextDriver] is, without the bonded-pair lookup. */
internal class RigDriver(
    private val rig: DriverRig,
) : TextDriver {
    override val callbacks: Set<BluetoothGattCallback> = rig.callbacks
    override val page: PageDriver = G2PageDriver(rig.g2)

    override fun bondedPair(): ArmPair = TestHooks.bondedPair

    override fun connect(pair: ArmPair) = rig.connect()

    override fun stopScan() = rig.g2.stopScan()

    override fun sendTextWall(text: String) = rig.g2.sendTextWall(text)

    override fun clearDisplay() = rig.g2.clearDisplay()

    override fun sendShutdown() = rig.g2.sendShutdown()

    override val nativeAiWriter: NativeAiWriter = G2NativeAiWriter(rig.g2)

    override val widget: WidgetPort = G2WidgetPort(rig.g2)

    override val settings: SettingsWriter = G2SettingsWriter(rig.g2)

    override fun disconnect() = rig.g2.disconnect()
}

/** SAT-PL-G7 driver run (the G7 test): the real `G2` over a fake GATT, with and without the adapter's gate. */
class G2DriverFakeGattTest {
    private val denied = setOf(0x10 to 1, 0x0D to 0, 0x0C to 2)

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun listen() {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true
            }
    }

    private fun allowedRows() = FrameGuard.ALLOWED.flatMap { (service, commands) -> commands.map { service to it } }

    private lateinit var rig: DriverRig

    /** The adapter over the real driver; the driver (and its `G2` object) is built by the adapter's factory call. */
    private fun glasses(pins: PinStore = MemoryPins()) =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(pins)) {
            RigDriver(DriverRig().also { rig = it })
        }

    /** Records what the driver asks the installed gate (service id, field-1 command), then asks it. */
    private fun spy(): List<Pair<Int, Int>> {
        val asked = CopyOnWriteArrayList<Pair<Int, Int>>()
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                asked += service to FieldOne.command(payload)
                gate.allow(service, payload)
            }
        return asked
    }

    @Test
    fun `no gate installed - the auth sequence, text, clear and shutdown put zero bytes on the GATT`() {
        assertSame(InitialHooks.gate, DriverHooks.gate, "this half must run against the driver's own gate default")
        listen()
        val asked = spy()
        val rig = DriverRig()
        rig.connect()
        rig.g2.sendTextWall("hello")
        rig.settle()
        rig.g2.clearDisplay()
        rig.g2.sendShutdown()
        rig.settle()
        assertTrue(asked.containsAll(listOf(0x80 to 4, 0x10 to 1, 0xE0 to 5)), "the driver did not try: $asked")
        assertEquals(emptyList<ByteArray>(), rig.packets())
    }

    @Test
    fun `through G2GlassesText only MIN rows reach the GATT, the text frame does, the post-auth rows do not`() {
        val glasses = glasses()
        val asked = spy()
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        val text = "HelloGlasses"
        glasses.showText(text)
        rig.settle()
        glasses.clear()
        rig.settle()
        glasses.release()
        rig.settle()
        val frames = rig.frames()
        assertTrue(asked.containsAll(denied), "the driver did not try the post-auth rows: $asked")
        assertTrue(frames.isNotEmpty())
        assertTrue(frames.all { it in allowedRows() }, "a frame outside the MIN rows reached the GATT: $frames")
        assertTrue(frames.none { it in denied }, "a post-auth row reached the GATT: $frames")
        assertTrue(0x80 to 4 in frames, "the auth frame is allowed: $frames")
        val written = rig.packets().map { it.toList() }
        val wanted = text.toByteArray().toList()
        val reached = written.any { it.windowed(wanted.size).contains(wanted) }
        assertTrue(reached, "the text frame did not reach the GATT: $frames")
    }

    @Test
    fun `allow-all gate - every value written to the GATT is a packet that buildPackets returned for a gated frame`() {
        listen()
        val frames = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload -> true.also { frames += service to payload.copyOf() } }
        val rig = DriverRig()
        rig.connect()
        rig.g2.sendTextWall("hello")
        rig.settle()
        rig.g2.clearDisplay()
        rig.g2.sendShutdown()
        rig.settle()
        val built = frames.flatMap { (service, payload) -> transportPackets(service, payload) }.map { it.toList() }
        val written = rig.packets().map { it.toList() }
        assertTrue(written.isNotEmpty())
        val strangers = written.filter { it !in built }
        assertEquals(emptyList<List<Byte>>(), strangers, "values on the GATT that buildPackets never returned")
    }

    /** Every packet list the driver's transport builds for one frame, over each sync id and both reserve flags. */
    private fun transportPackets(
        service: Int,
        payload: ByteArray,
    ): List<ByteArray> {
        val transport = Class.forName("app.hudcompanion.g2driver.sgcs.EvenBLETransport")
        val instance = transport.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val build =
            transport.getDeclaredMethod(
                "buildPackets",
                java.lang.Byte.TYPE,
                java.lang.Byte.TYPE,
                ByteArray::class.java,
                java.lang.Boolean.TYPE,
            )
        build.isAccessible = true
        return (0..SYNC_IDS).flatMap { sync ->
            listOf(false, true).flatMap { reserve ->
                @Suppress("UNCHECKED_CAST") // the transport returns List<ByteArray>
                build.invoke(instance, sync.toByte(), service.toByte(), payload, reserve) as List<ByteArray>
            }
        }
    }

    @Test
    fun `release raises the veto first, and a later connect or scan result is refused`() {
        val glasses = glasses()
        glasses.connect()
        assertFalse(DriverHooks.linkClosed)
        glasses.release()
        rig.settle()
        assertTrue(DriverHooks.linkClosed)
        val written = rig.packets().size
        glasses.connect()
        glasses.showText("late")
        rig.settle()
        assertEquals(GlassesTextState.RELEASED, glasses.state.value)
        assertEquals(written, rig.packets().size)
        DriverHooks.connectApiUsed = null
        rig.callbacks.forEach { GattConnect.connect(TestHooks.device, TestHooks.context, it) }
        assertEquals(null, DriverHooks.connectApiUsed, "a scan result after release opened a client")
    }

    private companion object {
        const val SYNC_IDS = 255
    }
}
