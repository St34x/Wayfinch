// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Hostile inbound `0x07` bytes: oversized, truncated, wrong field numbers, odd counts, one changed byte. */
class NativeAiDecoderEdgeTest {
    private val lines = mutableListOf<String>()
    private val decoder = NativeAiDecoder { lines += it }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun assertIgnored(
        payload: ByteArray,
        tail: String,
    ) {
        lines.clear()
        assertNull(decoder.decode(payload), tail)
        assertEquals(listOf("nativeai: inbound ignored $tail"), lines)
    }

    @Test
    fun `a megabyte of junk and a megabyte sub-message are ignored with one size-only line`() {
        assertIgnored(ByteArray(MEGABYTE) { 0xFF.toByte() }, "cmd=-1 bytes=$MEGABYTE")
        val head = bytes(0x08, 0x01, 0x1A, 0x80, 0x80, 0x40) // CTRL, field 3 declares 2^20 bytes
        val big = head + ByteArray(MEGABYTE)
        assertIgnored(big, "cmd=1 bytes=${big.size}")
    }

    @Test
    fun `a sub-message that declares more bytes than the frame holds is ignored`() {
        assertIgnored(bytes(0x08, 0x01, 0x1A, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x08, 0x01), "cmd=-1 bytes=10")
        assertIgnored(bytes(0x08, 0x01, 0x1A, 0x05, 0x08, 0x01), "cmd=-1 bytes=6")
    }

    @Test
    fun `every cut of a good CTRL frame is ignored with one line, and the whole frame is WAKE_UP`() {
        val frame = bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x01)
        for (size in 0 until frame.size) {
            lines.clear()
            assertNull(decoder.decode(frame.copyOf(size)), "cut at $size")
            assertEquals(1, lines.size, "cut at $size: $lines")
            assertTrue(lines.single().endsWith("bytes=$size"), lines.single())
        }
        lines.clear()
        assertEquals(NativeAiEvent.WakeUp(0x2A), decoder.decode(frame))
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a sub-message under another field number or a second CTRL is ignored, an unknown inner field is not`() {
        assertIgnored(bytes(0x08, 0x01, 0x22, 0x02, 0x08, 0x01), "cmd=1 bytes=6") // CTRL status under field 4
        assertIgnored(bytes(0x08, 0x09, 0x62, 0x02, 0x08, 0x05), "cmd=9 bytes=6") // heartbeat under field 12
        lines.clear()
        val innerExtra = bytes(0x08, 0x01, 0x1A, 0x04, 0x08, 0x01, 0x10, 0x05) // inner field 2 next to the status
        assertEquals(NativeAiEvent.WakeUp(0), decoder.decode(innerExtra), "read by field number (T1.458)")
        assertEquals(emptyList<String>(), lines)
        assertIgnored(bytes(0x08, 0x01, 0x1A, 0x02, 0x08, 0x01, 0x1A, 0x02, 0x08, 0x02), "cmd=1 bytes=10") // two
        assertIgnored(bytes(0x08, 0x01, 0x1A, 0x04, 0x08, 0x01, 0x08, 0x02), "cmd=1 bytes=8") // status twice
        assertIgnored(bytes(0x08, 0x05, 0x1A, 0x02, 0x08, 0x01), "cmd=5 bytes=6") // known body, unknown command
    }

    @Test
    fun `a heartbeat count above Int MAX or negative is ignored and Int MAX itself is echoed`() {
        assertIgnored(bytes(0x08, 0x09, 0x5A, 0x06, 0x08, 0x80, 0x80, 0x80, 0x80, 0x08), "cmd=9 bytes=10") // 2^31
        val minusOne = bytes(0x08, 0x09, 0x5A, 0x0B, 0x08) + ByteArray(9) { 0xFF.toByte() } + bytes(0x01)
        assertIgnored(minusOne, "cmd=9 bytes=${minusOne.size}")
        val max = bytes(0x08, 0x09, 0x5A, 0x06, 0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0x07)
        assertEquals(NativeAiEvent.HeartbeatEcho(Int.MAX_VALUE), decoder.decode(max))
    }

    @Test
    fun `any one byte changed in a good frame gives an event or one size-only line, never an exception`() {
        val frames =
            listOf(
                bytes(0x08, 0x01, 0x10, 0x2A, 0x1A, 0x02, 0x08, 0x01),
                bytes(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x02),
                bytes(0x08, 0x09, 0x5A, 0x02, 0x08, 0x05),
            )
        for (frame in frames) {
            for (at in frame.indices) {
                for (value in 0..0xFF) assertOneChange(frame, at, value)
            }
        }
    }

    private fun assertOneChange(
        frame: ByteArray,
        at: Int,
        value: Int,
    ) {
        val changed = frame.copyOf().also { it[at] = value.toByte() }
        lines.clear()
        val event = decoder.decode(changed)
        val expected = if (event == null) 1 else 0
        assertEquals(expected, lines.size, "byte $at = $value of ${frame.size}: $lines")
        assertTrue(lines.all { SHAPE.matches(it) }, lines.toString())
    }

    private companion object {
        const val MEGABYTE = 1 shl 20
        val SHAPE = Regex("nativeai: inbound ignored cmd=-?\\d+ bytes=\\d+")
    }
}
