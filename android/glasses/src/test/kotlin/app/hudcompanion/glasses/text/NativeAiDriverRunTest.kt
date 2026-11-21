// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.sgcs.G2
import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Hunk H6 end to end: inbound `0x07` payloads go into the real vendored driver and reach the adapter as events. */
class NativeAiDriverRunTest {
    private val driver = G2()
    private val seen = CopyOnWriteArrayList<NativeAiEvent>()
    private lateinit var text: G2GlassesText

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        CoroutineScope(Dispatchers.Unconfined).launch { text.nativeAiEvents.collect { seen += it } }
        TestHooks.logLines.clear()
    }

    @AfterEach
    fun restore() {
        text.release()
        TestHooks.reset()
    }

    private fun deliver(payload: ByteArray) {
        G2::class.java
            .getDeclaredMethod("handleEvenAIResponse", ByteArray::class.java)
            .apply { isAccessible = true }
            .invoke(driver, payload)
    }

    @Test
    fun `window frames reach the adapter as typed events`() {
        deliver(NativeAiFrames.enter(1))
        deliver(NativeAiFrames.heartbeat(2, 5))
        deliver(NativeAiFrames.exit(3))
        assertEquals(listOf(NativeAiEvent.Enter, NativeAiEvent.HeartbeatEcho(5), NativeAiEvent.Exit), seen.toList())
    }

    @Test
    fun `an echoed question leaves no event and its words appear in no log line`() {
        deliver(NativeAiFrames.ask(1, "private question words"))
        assertEquals(emptyList<NativeAiEvent>(), seen.toList())
        val lines = TestHooks.logLines.toList()
        assertTrue(lines.any { it.startsWith("G2: EvenAI cmd=4") || it.startsWith("G2: EvenAI cmd=3") }, "$lines")
        val hex = "private question words".toByteArray().joinToString("") { "%02X".format(it) }
        assertTrue(lines.none { "private" in it || hex in it || "raw=" in it }, "$lines")
    }

    @Test
    fun `after release the old adapter's sink raises nothing`() {
        text.release()
        deliver(NativeAiFrames.enter(1))
        assertEquals(emptyList<NativeAiEvent>(), seen.toList())
    }
}
