// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Inbound `0x07`: WAKE_UP, ENTER, EXIT, STREAM_COMPLETE, SCROLL, heartbeat echo; the rest ignored, no text. */
class NativeAiDecoderTest {
    private val lines = mutableListOf<String>()
    private val decoder = NativeAiDecoder { lines += it }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun ctrl(status: Int) = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, status)

    @Test
    fun `CTRL statuses 1 2 3 are WAKE_UP with its magic, ENTER and EXIT, with no log line`() {
        assertEquals(NativeAiEvent.WakeUp(0x2A), decoder.decode(ctrl(1)))
        assertEquals(NativeAiEvent.Enter, decoder.decode(ctrl(2)))
        assertEquals(NativeAiEvent.Exit, decoder.decode(ctrl(3)))
        assertEquals(NativeAiEvent.WakeUp(0), decoder.decode(bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x01)), "no magic")
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `the phone's own frames decode back to what they say (round trip)`() {
        assertEquals(NativeAiEvent.Enter, decoder.decode(NativeAiFrames.enter(7)))
        assertEquals(NativeAiEvent.Exit, decoder.decode(NativeAiFrames.exit(-1)))
        assertEquals(NativeAiEvent.HeartbeatEcho(42), decoder.decode(NativeAiFrames.heartbeat(9, 42)))
        assertEquals(NativeAiEvent.HeartbeatEcho(0), decoder.decode(NativeAiFrames.heartbeat(9, 0)))
    }

    @Test
    fun `the real 20-byte WAKE_UP and 14-byte close of his glasses, with field 14, decode (log 5153)`() {
        for (wake in RealFrames.WAKE_UPS) {
            assertEquals(20, wake.bytes.size, wake.name)
            assertEquals(NativeAiEvent.WakeUp(wake.magic), decoder.decode(wake.bytes), wake.name)
        }
        for (close in RealFrames.CLOSES) {
            assertEquals(14, close.bytes.size, close.name)
            assertEquals(NativeAiEvent.Exit, decoder.decode(close.bytes), close.name)
        }
        assertEquals(emptyList<String>(), lines, "a known frame with an extra field gives no ignored line")
    }

    @Test
    fun `the other inbound commands of the voice chain still decode with an extra unknown field`() {
        val tail14 = bytes(0x72, 0x03, 0x01, 0x02, 0x03) // field 14, length-delimited
        val tail15 = bytes(0x78, 0x07) // field 15, varint
        val enter = ctrl(2)
        val complete = bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x02)
        val scroll = bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x01)
        val echo = bytes(0x08, 0x09, 0x10, 0x01, 0x5A, 0x02, 0x08, 0x05)
        for (tail in listOf(tail14, tail15)) {
            assertEquals(NativeAiEvent.Enter, decoder.decode(enter + tail))
            assertEquals(NativeAiEvent.Exit, decoder.decode(ctrl(3) + tail), "exit")
            assertEquals(NativeAiEvent.StreamComplete, decoder.decode(complete + tail), "end of the answer")
            assertEquals(NativeAiEvent.Scroll, decoder.decode(scroll + tail))
            assertEquals(NativeAiEvent.HeartbeatEcho(5), decoder.decode(echo + tail))
        }
        val innerExtra = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x08, 0x01, 0x10, 0x05)
        assertEquals(NativeAiEvent.WakeUp(0x2A), decoder.decode(innerExtra), "an unknown inner field is ignored too")
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `EVENT sub 4 is still ignored with an extra field, with one size-only line`() {
        val sub4 = bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x04, 0x72, 0x02, 0x01, 0x02)
        assertNull(decoder.decode(sub4))
        assertEquals(listOf("nativeai: inbound ignored cmd=8 bytes=12"), lines)
    }

    @Test
    fun `EVENT 2 is STREAM_COMPLETE and EVENT 1 is SCROLL`() {
        val complete = bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x02)
        assertEquals(NativeAiEvent.StreamComplete, decoder.decode(complete))
        assertEquals(NativeAiEvent.Scroll, decoder.decode(bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x01)))
        val noMagic = bytes(0x08, 0x08, 0x52, 0x02, 0x08, 0x02)
        assertEquals(NativeAiEvent.StreamComplete, decoder.decode(noMagic), "no magic")
    }

    @Test
    fun `unknown kinds and values are ignored and logged with command and size only`() {
        val config = bytes(0x08, 0x0A, 0x10, 0x05, 0x6A, 0x04, 0x08, 0x01, 0x10, 0x20) // CONFIG echo
        val cases =
            listOf(
                config to "cmd=10 bytes=10",
                ctrl(4) to "cmd=1 bytes=8",
                bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x07) to "cmd=8 bytes=8",
                bytes(0x08, 0x2A) to "cmd=42 bytes=2",
                bytes(0x08, 0x01, 0x10) to "cmd=-1 bytes=3", // truncated
                bytes() to "cmd=-1 bytes=0",
                bytes(0x08, 0x01, 0x10, 0x2A, 0x72, 0x02, 0x08, 0x01) to "cmd=1 bytes=8", // only field 14, no CTRL
            )
        for ((payload, tail) in cases) {
            lines.clear()
            assertNull(decoder.decode(payload), tail)
            assertEquals(listOf("nativeai: inbound ignored $tail"), lines)
        }
    }

    @Test
    fun `a CTRL frame with an extra top-level field is read by its field number, not dropped`() {
        val extra = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x02, 0x20, 0x01)
        assertEquals(NativeAiEvent.Enter, decoder.decode(extra))
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `an inbound ASK or REPLY with text is ignored and its text reaches no log line`() {
        val secret = "my bank PIN is 4711, Жора"
        for (frame in listOf(NativeAiFrames.ask(3, secret), NativeAiFrames.replyChunk(3, secret.toByteArray()))) {
            lines.clear()
            assertNull(decoder.decode(frame))
            assertEquals(1, lines.size)
            assertFalse(lines.single().contains("4711") || lines.single().contains("Жора"), lines.single())
            assertEquals("nativeai: inbound ignored cmd=${frame[1].toInt()} bytes=${frame.size}", lines.single())
        }
    }

    @Test
    fun `a throwing log port loses the line and the decoder goes on`() {
        val failing = NativeAiDecoder { error("port down") }
        assertNull(failing.decode(bytes(0x08, 0x2A)))
        assertEquals(NativeAiEvent.WakeUp(0x2A), failing.decode(ctrl(1)))
    }
}
