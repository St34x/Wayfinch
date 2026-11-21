// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.glasses.text.log.LogMask
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** T1.458: the one content-free line of every inbound `0x07` frame: arm, command, status, magic, unknown shapes. */
class NativeAiFrameLineTest {
    private val lines = mutableListOf<String>()
    private val events = mutableListOf<NativeAiEvent>()
    private val inbound = NativeAiInbound({ lines += it }) { events += it }

    private fun line(
        arm: String,
        frame: ByteArray,
    ) = NativeAiFrameLine.of(arm, frame)

    @Test
    fun `the real WAKE_UP line names arm, status, magic, size and field 14 by wire type and length only`() {
        val (lenWake, varWake, firstWake) = RealFrames.WAKE_UPS
        assertEquals("nativeai: in arm=L cmd=1 status=1 magic=42 bytes=20 unknown=14:w2:10", line("L", lenWake.bytes))
        assertEquals("nativeai: in arm=R cmd=1 status=1 magic=200 bytes=20 unknown=14:w0:10", line("R", varWake.bytes))
        assertEquals(line("L", lenWake.bytes), line("L", firstWake.bytes))
        val (lenClose, varClose) = RealFrames.CLOSES
        assertEquals("nativeai: in arm=L cmd=1 status=3 magic=42 bytes=14 unknown=14:w2:4", line("L", lenClose.bytes))
        assertEquals("nativeai: in arm=L cmd=1 status=3 magic=42 bytes=14 unknown=14:w0:5", line("L", varClose.bytes))
    }

    @Test
    fun `no line ever shows the value of field 14, before or after the mask`() {
        val secret = RealFrames.FIELD14_SECRET.decodeToString()
        val hex = RealFrames.FIELD14_SECRET.joinToString("") { "%02x".format(it) }
        for (frame in RealFrames.WAKE_UPS + RealFrames.CLOSES) {
            val raw = line("L", frame.bytes)
            for (text in listOf(raw, LogMask.mask(raw))) {
                assertFalse(secret in text || "SECRET" in text, text)
                assertFalse(hex in text.lowercase(), text)
                assertFalse(RealFrames.FIELD14_VARINT.toString() in text, text)
                assertFalse("18446744073709551615" in text, text) // the 10-byte varint as unsigned
            }
        }
    }

    @Test
    fun `the inbound sink writes the frame line with the arm, then hands on the typed event`() {
        inbound.accept(RealFrames.WAKE_UPS.first().bytes, "L")
        inbound.accept(RealFrames.CLOSES.first().bytes, "R")
        assertEquals(listOf(NativeAiEvent.WakeUp(0x2A), NativeAiEvent.Exit), events)
        assertEquals(2, lines.size, "$lines")
        assertEquals("nativeai: in arm=L cmd=1 status=1 magic=42 bytes=20 unknown=14:w2:10", lines[0])
        assertEquals("nativeai: in arm=R cmd=1 status=3 magic=42 bytes=14 unknown=14:w2:4", lines[1])
    }

    @Test
    fun `EVENT sub 4, a heartbeat echo and an inner unknown field are named by shape`() {
        val sub4 = byteArrayOf(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x04, 0x72, 0x02, 0x01, 0x02)
        assertEquals("nativeai: in arm=L cmd=8 sub=4 magic=1 bytes=12 unknown=14:w2:2", line("L", sub4))
        assertEquals("nativeai: in arm=? cmd=9 count=7 magic=3 bytes=8", line("?", NativeAiFrames.heartbeat(3, 7)))
        val inner = byteArrayOf(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x04, 0x08, 0x01, 0x10, 0x05)
        val expected = "nativeai: in arm=L cmd=1 status=1 magic=42 bytes=10 inner_unknown=2:w0:1"
        assertEquals(expected, line("L", inner))
    }

    @Test
    fun `an echoed ASK shows sizes only, and malformed bytes show the size`() {
        val ask = NativeAiFrames.ask(5, "secret words of the wearer 4711")
        val text = line("L", ask)
        assertEquals("nativeai: in arm=L cmd=3 magic=5 bytes=${ask.size}", text)
        assertFalse("secret" in text || "4711" in text, text)
        assertEquals("nativeai: in arm=L cmd=-1 bytes=3 malformed", line("L", byteArrayOf(0x08, 0x01, 0x10)))
        assertEquals("nativeai: in arm=L cmd=-1 magic=0 bytes=0", line("L", ByteArray(0)))
    }
}
