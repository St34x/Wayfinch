// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.port.FakeGlasses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The fake of the public link (for the owner's tests): the real rows, scripted events and mic packets, records. */
class FakeNativeAiLinkTest {
    private val link = FakeNativeAiLink()
    private val jobs = mutableListOf<Job>()

    @AfterEach
    fun stop() = jobs.forEach { it.cancel() }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `send records a frame the FrameGuard rows allow and refuses CONFIG, as the real link does`() {
        val ask = NativeAiFrames.ask(1, "hi")
        val config = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x02, 0x10, 0x20)
        assertTrue(link.send(ask))
        assertFalse(link.send(config), "a fake that allows CONFIG hides a wiring bug from the owner's tests")
        assertEquals(listOf(ask.toList()), link.sent.map { it.toList() })
    }

    @Test
    fun `send is false while the fake link is down`() {
        link.connected = false
        assertFalse(link.send(NativeAiFrames.enter(1)))
        assertEquals(0, link.sent.size)
    }

    @Test
    fun `scripted events reach a collector and scripted mic packets follow the tap rules`() {
        val events = CopyOnWriteArrayList<NativeAiEvent>()
        val mic = CopyOnWriteArrayList<ByteArray>()
        jobs += CoroutineScope(Dispatchers.Unconfined).launch { link.events.collect { events += it } }
        link.emit(NativeAiEvent.WakeUp(7))
        link.mic(ByteArray(200))
        assertEquals(listOf<NativeAiEvent>(NativeAiEvent.WakeUp(7)), events.toList())
        assertEquals(1L, link.micDropped, "nobody collects: the packet is dropped")
        jobs += CoroutineScope(Dispatchers.Unconfined).launch { link.micPackets().collect { mic += it } }
        link.mic(ByteArray(200))
        assertEquals(1, mic.size)
        assertEquals(1L, link.micAccepted)
    }

    @Test
    fun `FakeGlasses carries one, so a port test needs no second object`() {
        val glasses = FakeGlasses()
        assertTrue(glasses.nativeAi.send(NativeAiFrames.enter(1)))
        assertEquals(1, glasses.nativeAi.sent.size)
    }
}
