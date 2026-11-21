// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.GattConnect
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.text.log.GlassesLog
import app.hudcompanion.glasses.text.pin.ArmPair
import app.hudcompanion.glasses.text.pin.PinGuard
import app.hudcompanion.glasses.text.pin.PinRead
import app.hudcompanion.glasses.text.pin.PinStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * Edges of the failed pin write (T1.324 d8) that the main driver-run test does not reach: the driver's disconnect still
 * queued on the main looper, a new adapter after a failure, and the guard's flag against a store that changes later.
 */
class PinWriteFailEdgesTest {
    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    private lateinit var rig: DriverRig

    /** Work posted to the "main looper" that has not run yet. */
    private val queued = CopyOnWriteArrayList<Runnable>()
    private val deferred = Executor { queued += it }

    /** (service id, field-1 command, verdict) of every frame the gate was asked once the pin write had failed. */
    private val after = CopyOnWriteArrayList<Triple<Int, Int, Boolean>>()

    @Volatile private var failed = false

    private fun adapter(
        pins: PinStore,
        main: Executor,
    ): G2GlassesText {
        val log = GlassesLog { line -> if (line == G2GlassesText.PIN_NOT_STORED) failed = true }
        val links = Links(pins, log)
        val glasses = G2GlassesText(TestHooks.context, main, links) { RigDriver(DriverRig().also { rig = it }) }
        val gate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val allowed = gate.allow(service, payload)
                if (failed) after += Triple(service, FieldOne.command(payload), allowed)
                allowed
            }
        return glasses
    }

    private fun refusing() = MemoryPins().apply { refuses = true }

    private fun heartbeats() {
        // T1.450: a tick that fires while the driver still thinks the link is booted and our page is up (the
        // heartbeats skip otherwise), so the gate is asked
        app.hudcompanion.g2driver.DeviceStore
            .apply("glasses", "fullyBooted", true)
        rig.setField("pageCreated", true)
        app.hudcompanion.g2driver.LinkHooks.pageHeld = false // our page up: the screen taken
        listOf("sendDevSettingsHeartbeat", "sendEvenHubHeartbeat").forEach { name ->
            rig.g2.javaClass
                .getDeclaredMethod(name)
                .apply { isAccessible = true }
                .invoke(rig.g2)
        }
    }

    @Test
    fun `with the disconnect still queued on the main looper the gate alone keeps every frame off the GATT`() {
        val glasses = adapter(refusing(), deferred)
        glasses.connect()
        queued.removeAt(0).run() // the connect: auth completes, the pin write fails
        assertTrue(failed, "the pin write did not fail")
        assertEquals(1, queued.size, "the driver's disconnect should be the one queued job")
        assertTrue(DriverHooks.linkClosed, "the veto was not raised on the calling thread")
        // the frames the gate allowed before the failure (the auth burst) may still sit on the driver's write thread
        // on a loaded host: let them land first, so the baseline holds every pre-failure packet and nothing later
        rig.settle()
        val written = rig.packets().size
        // a heartbeat timer tick that fires before the queued disconnect runs
        DeviceStore.apply("glasses", "fullyBooted", true)
        heartbeats()
        rig.g2.sendTextWall("late text")
        rig.g2.clearDisplay()
        rig.settle()
        val asked = after.map { it.first to it.second }
        assertAll(
            { assertEquals(written, rig.packets().size, "a frame reached the GATT while the disconnect was queued") },
            { assertTrue(0x80 to 14 in asked && 0xE0 to 12 in asked, "both heartbeats were not asked: $asked") },
            { assertEquals(emptyList<Triple<Int, Int, Boolean>>(), after.filter { it.third }, "frames let through") },
            { assertEquals(GlassesTextState.ERROR, glasses.state.value) },
        )
        queued.removeAt(0).run() // now the disconnect
        glasses.connect()
        queued.toList().also { queued.clear() }.forEach(Runnable::run) // the refused connect
        DriverHooks.connectApiUsed = null
        rig.callbacks.forEach { GattConnect.connect(TestHooks.device, TestHooks.context, it) }
        assertNull(DriverHooks.connectApiUsed, "a scan result reached connectGatt after the disconnect")
        assertNull(rig.getField("leftGatt"))
        assertNull(rig.getField("rightGatt"))
    }

    @Test
    fun `a new adapter with a working store connects after a failed pin write and the failed one stays dead`() {
        val first = adapter(refusing(), TestHooks.direct)
        first.connect()
        assertEquals(GlassesTextState.ERROR, first.state.value)
        val firstRig = rig
        val written = firstRig.packets().size
        val second = adapter(MemoryPins(), TestHooks.direct)
        assertEquals(GlassesTextState.RELEASED, first.state.value, "the new adapter did not release the failed one")
        second.connect()
        assertEquals(GlassesTextState.CONNECTED, second.state.value)
        assertFalse(DriverHooks.linkClosed, "the veto stayed up under the new adapter")
        assertTrue(0x80 to 4 in rig.frames(), "the new adapter's auth frame was denied: ${rig.frames()}")
        first.connect()
        first.showText("stale")
        firstRig.settle()
        assertEquals(written, firstRig.packets().size, "the failed adapter wrote after its replacement took over")
        assertEquals(GlassesTextState.CONNECTED, second.state.value)
    }

    /** A store whose backing memory can be swapped, for a pin that appears (another process) after the failed write. */
    private class Swappable(
        var inner: MemoryPins,
    ) : PinStore {
        override fun read(): PinRead = inner.read()

        override fun write(pair: ArmPair): Boolean = inner.write(pair)

        override fun clear(): Boolean = inner.clear()
    }

    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else "B6" }.joinToString(":")

    @Test
    fun `while the write flag is set no address is admitted, not even with a pin in the store, until auth sees it`() {
        val pair = ArmPair(address(0x71), address(0x72))
        val other = ArmPair(address(0x73), address(0x74))
        val store = Swappable(refusing())
        val guard = PinGuard(store)
        guard.target { pair }
        assertFalse(guard.authCompleted())
        store.inner = MemoryPins(pair) // a pin appears: the flag still holds the guard shut
        val shut = listOf(pair.left, pair.right, other.left, other.right, null)
        assertEquals(shut.map { false }, shut.map { guard.admits(it) }, "an address was admitted with the flag set")
        guard.forget() // forget does not reopen it either
        store.inner = MemoryPins(pair)
        assertEquals(shut.map { false }, shut.map { guard.admits(it) }, "forget reopened the guard")
        guard.target { pair }
        assertTrue(guard.authCompleted(), "a pin in place counts as stored")
        assertAll(
            { assertTrue(guard.admits(pair.left) && guard.admits(pair.right)) },
            { assertFalse(guard.admits(other.left) || guard.admits(other.right) || guard.admits(null)) },
        )
    }
}
