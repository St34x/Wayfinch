// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceManager
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import app.hudcompanion.glasses.gate.NativeAiPrompt
import app.hudcompanion.glasses.port.NativeAiLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The public [NativeAiLink] of [G2GlassesText] over a fake driver (T1.443, C2): the `0x07` send passes the FrameGuard
 * rows (an ASK goes out, CONFIG and SKILL never do, and a denied frame reaches the driver not at all), the mic flow
 * follows the adapter's ownership of the hooks, and the events are the decoded inbound `0x07` frames.
 */
class NativeAiLinkTest {
    private var driver: FakeTextDriver? = null
    private val jobs = mutableListOf<Job>()

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() {
        jobs.forEach { it.cancel() }
        TestHooks.reset()
    }

    private fun adapter(): G2GlassesText =
        G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver().also { driver = it } }

    private fun connected(): G2GlassesText =
        adapter().also {
            it.connect()
            checkNotNull(DriverHooks.listener).authDone() // T1.450: CONNECTED only after both arms' auth answers
            TestHooks.logLines.clear()
        }

    private fun fake(): FakeTextDriver = checkNotNull(driver)

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private val ask = NativeAiFrames.ask(1, "Привет")
    private val config = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x02, 0x10, 0x20) // G2.kt setHeyEven(false)
    private val configOn = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x04, 0x08, 0x01, 0x10, 0x20)
    private val skill = bytes(0x08, 0x06, 0x10, 0x11, 0x42, 0x04, 0x08, 0x01, 0x10, 0x03)

    private fun mic(packet: ByteArray) = DeviceManager.getInstance().handleGlassesMicData(packet, 40)

    private fun packet(index: Int) = ByteArray(200) { (index * 3 + it).toByte() }

    private fun collect(
        link: NativeAiLink,
        into: MutableList<ByteArray>,
    ): Job =
        CoroutineScope(Dispatchers.Unconfined)
            .launch { link.micPackets().collect { into += it } }
            .also { jobs += it }

    // --- the 0x07 send through the FrameGuard rows --------------------------------------------------------------

    @Test
    fun `Given an ASK frame, When send runs, Then it goes to the driver unchanged and send is true`() {
        val link = connected().nativeAi
        assertTrue(link.send(ask))
        assertEquals(1, fake().nativeAiFrames.size)
        assertTrue(ask.contentEquals(fake().nativeAiFrames.single()))
    }

    @Test
    fun `every row of the product frames is sent, in the order given`() {
        val link = connected().nativeAi
        val frames =
            listOf(
                NativeAiFrames.enter(1),
                NativeAiFrames.heartbeat(2, 0),
                ask,
                NativeAiFrames.analyse(3),
                NativeAiFrames.replyChunk(4, "Ответ".toByteArray()),
                NativeAiFrames.prompt(5, NativeAiPrompt.NETWORK_ERR),
                NativeAiFrames.exit(6),
            )
        frames.forEach { assertTrue(link.send(it), "frame ${it.toList()}") }
        assertEquals(frames.map { it.toList() }, fake().nativeAiFrames.map { it.toList() })
    }

    @Test
    fun `Given a CONFIG or SKILL frame, Then it is DENY, send returns false and nothing reaches the driver`() {
        val link = connected().nativeAi
        assertFalse(link.send(config), "CONFIG (Hey Even off) was sent")
        assertFalse(link.send(configOn), "CONFIG (Hey Even on) was sent")
        assertFalse(link.send(skill), "SKILL was sent")
        assertEquals(emptyList<List<Byte>>(), fake().nativeAiFrames.map { it.toList() })
        assertTrue("DENY svc=0x07 cmd=10 bytes=${config.size}" in TestHooks.logLines, "${TestHooks.logLines}")
        assertTrue(TestHooks.logLines.none { it.startsWith("ALLOW") }, "${TestHooks.logLines}")
    }

    @Test
    fun `a malformed, empty, oversize or smuggled 0x07 payload is denied like CONFIG`() {
        val link = connected().nativeAi
        val smuggled = bytes(0x08, 0x01, 0x10, 0x11, 0x1A, 0x02, 0x08, 0x02, 0x6A, 0x02, 0x10, 0x20) // CTRL + field 13
        val tooLong = NativeAiFrames.ask(1, "x".repeat(NativeAiFrames.MAX_TEXT_BYTES)) + bytes(0, 0)
        listOf(ByteArray(0), bytes(0x08), bytes(0x08, 0x03), smuggled, tooLong, ByteArray(700)).forEach {
            assertFalse(link.send(it), "payload ${it.size} B")
        }
        assertTrue(fake().nativeAiFrames.isEmpty())
    }

    @Test
    fun `the driver gets a copy, a later write by the caller cannot change what was checked`() {
        val link = connected().nativeAi
        val own = ask.copyOf()
        assertTrue(link.send(own))
        assertNotSame(own, fake().nativeAiArrays.single())
    }

    @Test
    fun `send is false and writes nothing before the link is up, after a failed write, and after release`() {
        val glasses = adapter()
        assertFalse(glasses.nativeAi.send(ask), "no link yet")
        glasses.connect()
        assertFalse(glasses.nativeAi.send(ask), "connecting, not connected")
        checkNotNull(DriverHooks.listener).authDone()
        fake().nativeAiFails = true
        assertFalse(glasses.nativeAi.send(ask), "a failing driver write must be reported as not sent")
        fake().nativeAiFails = false
        assertTrue(glasses.nativeAi.send(ask))
        glasses.release()
        assertFalse(glasses.nativeAi.send(ask), "released")
        assertEquals(1, fake().nativeAiFrames.size)
    }

    @Test
    fun `an old adapter that a newer one replaced sends nothing`() {
        val old = connected()
        val oldDriver = fake()
        val newer = adapter()
        assertFalse(old.nativeAi.send(ask))
        assertTrue(oldDriver.nativeAiFrames.isEmpty())
        assertSame(newer.nativeAi, newer.nativeAi, "one link object per adapter")
    }

    // --- the mic tap ---------------------------------------------------------------------------------------------

    @Test
    fun `Given the hooks are owned and nobody collects micPackets, Then a driver packet is dropped and counted`() {
        val link = connected().nativeAi
        mic(packet(0))
        assertEquals(1L, link.micDropped)
        assertEquals(0L, link.micAccepted)
        val seen = CopyOnWriteArrayList<ByteArray>()
        collect(link, seen)
        assertEquals(0, seen.size, "a packet from before the collect was buffered")
    }

    @Test
    fun `Given a collector, When 10 packets arrive through the driver shim, Then 10 equal arrays come out in order`() {
        val link = connected().nativeAi
        val seen = CopyOnWriteArrayList<ByteArray>()
        val job = collect(link, seen)
        repeat(10) { mic(packet(it)) }
        assertEquals(10, seen.size)
        seen.forEachIndexed { index, bytes -> assertTrue(packet(index).contentEquals(bytes), "packet $index") }
        assertEquals(10L, link.micAccepted)
        job.cancel()
        mic(packet(10))
        assertEquals(10, seen.size, "the tap was still armed after the collector was cancelled")
        assertEquals(10L, link.micAccepted)
        assertEquals(1L, link.micDropped)
    }

    @Test
    fun `Given a released adapter, When a packet arrives, Then no flow emits and the hook is null`() {
        val glasses = connected()
        val seen = CopyOnWriteArrayList<ByteArray>()
        val job = collect(glasses.nativeAi, seen)
        mic(packet(0))
        glasses.release()
        assertNull(DriverHooks.mic, "the released adapter's tap is still installed")
        mic(packet(1))
        assertEquals(1, seen.size)
        assertTrue(job.isCompleted, "the collector of a released adapter keeps waiting")
    }

    @Test
    fun `a late release of the old adapter leaves the new adapter's tap installed`() {
        val old = adapter()
        val newer = adapter() // releases the old one first
        val seen = CopyOnWriteArrayList<ByteArray>()
        collect(newer.nativeAi, seen)
        old.release()
        mic(packet(0))
        assertEquals(1, seen.size)
        assertEquals(0L, old.nativeAi.micAccepted)
    }

    @Test
    fun `the old adapter's collector gets nothing once a newer adapter owns the hooks`() {
        val old = adapter()
        val oldSeen = CopyOnWriteArrayList<ByteArray>()
        collect(old.nativeAi, oldSeen)
        val newer = adapter()
        val newSeen = CopyOnWriteArrayList<ByteArray>()
        collect(newer.nativeAi, newSeen)
        mic(packet(0))
        assertEquals(0, oldSeen.size)
        assertEquals(1, newSeen.size)
    }

    @Test
    fun `no log line of the adapter holds audio, the mic counters write a line at packet 1 and every 50th`() {
        val link = connected().nativeAi
        collect(link, CopyOnWriteArrayList())
        repeat(5) { mic(packet(it)) }
        val first = TestHooks.logLines.toList()
        assertEquals(1, first.size, "$first")
        val counters = Regex("audio: arm=\\S+ packets=1 accepted=1 dropped=0( [a-z_]+=-?\\d+)+")
        assertTrue(first.single().matches(counters), first[0])
        repeat(45) { mic(packet(it)) }
        assertEquals(2, TestHooks.logLines.size, "${TestHooks.logLines}")
        assertTrue(TestHooks.logLines.last().contains(" packets=50 accepted=50 "), TestHooks.logLines.last())
    }

    // --- events --------------------------------------------------------------------------------------------------

    @Test
    fun `the link's events are the decoded inbound 0x07 frames`() {
        val glasses = adapter()
        val seen = CopyOnWriteArrayList<NativeAiEvent>()
        jobs += CoroutineScope(Dispatchers.Unconfined).launch { glasses.nativeAi.events.collect { seen += it } }
        val driver = G2()
        listOf(NativeAiFrames.heartbeat(1, 3), NativeAiFrames.exit(2)).forEach {
            G2::class.java
                .getDeclaredMethod("handleEvenAIResponse", ByteArray::class.java)
                .apply { isAccessible = true }
                .invoke(driver, it)
        }
        assertEquals(listOf(NativeAiEvent.HeartbeatEcho(3), NativeAiEvent.Exit), seen.toList())
    }
}
