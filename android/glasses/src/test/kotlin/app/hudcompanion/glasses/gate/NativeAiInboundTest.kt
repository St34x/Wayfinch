// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The inbound sink: decoded events go out; every frame gets one content-free frame line (T1.458), a frame the decoder
 * does not know one more ignored line; no line holds payload text.
 */
class NativeAiInboundTest {
    private val lines = mutableListOf<String>()
    private val events = mutableListOf<NativeAiEvent>()
    private val inbound = NativeAiInbound({ lines += it }) { events += it }

    @Test
    fun `a known frame becomes one typed event and only its frame line`() {
        inbound.accept(NativeAiFrames.enter(3))
        inbound.accept(NativeAiFrames.heartbeat(4, 9))
        assertEquals(listOf(NativeAiEvent.Enter, NativeAiEvent.HeartbeatEcho(9)), events)
        assertEquals(
            listOf(
                "nativeai: in arm=? cmd=1 status=2 magic=3 bytes=8",
                "nativeai: in arm=? cmd=9 count=9 magic=4 bytes=8",
            ),
            lines,
        )
    }

    @Test
    fun `an echoed question or reply gives no event and its words are in no log line`() {
        val words = "secret words of the wearer"
        inbound.accept(NativeAiFrames.ask(1, words))
        NativeAiFrames.replyChunks(words).forEach { inbound.accept(NativeAiFrames.replyChunk(2, it)) }
        assertEquals(emptyList<NativeAiEvent>(), events)
        assertEquals(4, lines.size)
        assertTrue(lines.all { "secret" !in it && "words" !in it }, "$lines")
        assertEquals(2, lines.count { it.startsWith("nativeai: inbound ignored cmd=") }, "$lines")
        assertEquals(2, lines.count { it.startsWith("nativeai: in arm=? cmd=") }, "$lines")
    }

    @Test
    fun `garbage gives no event and no exception`() {
        inbound.accept(ByteArray(0))
        inbound.accept(byteArrayOf(0x08, 0x01, 0x10))
        assertEquals(emptyList<NativeAiEvent>(), events)
        assertEquals(4, lines.size, "$lines")
    }
}
