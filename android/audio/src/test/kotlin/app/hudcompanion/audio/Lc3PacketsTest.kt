// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.444: 205 B = 5 x 40 B frames from offset 0 plus a trailer that is in no frame; other sizes drop and count. */
class Lc3PacketsTest {
    /** Frame i is 40 bytes of value i + 1; the trailer bytes are 0xA1..0xA5, values no frame holds. */
    private fun packet(trailer: Int): ByteArray =
        ByteArray(Lc3Packets.FRAMES_ONLY_BYTES) { (it / Lc3Packets.FRAME_BYTES + 1).toByte() } +
            ByteArray(trailer) { (TRAILER_BASE + it).toByte() }

    private fun checkFromOffsetZero(frames: (ByteArray) -> List<ByteArray>) {
        val out = frames(packet(trailer = 5))
        assertEquals(Lc3Packets.FRAMES_PER_PACKET, out.size)
        out.forEachIndexed { i, f ->
            assertEquals(List(Lc3Packets.FRAME_BYTES) { (i + 1).toByte() }, f.toList(), "frame $i")
        }
        assertTrue(out.none { f -> f.any { it.toInt() and BYTE_MASK >= TRAILER_BASE } }, "trailer byte in a frame")
    }

    @Test
    fun `205 B gives 5 frames of 40 B from offset 0 and the trailer is in none`() {
        val packets = Lc3Packets()
        checkFromOffsetZero(packets::frames)
        assertEquals(0, packets.dropped)
    }

    @Test
    fun `planted negative - frames cut from offset 5 fail the offset check`() {
        val fromFive = { p: ByteArray ->
            List(Lc3Packets.FRAMES_PER_PACKET) { i -> p.copyOfRange(5 + i * 40, 5 + (i + 1) * 40) }
        }
        assertThrows(AssertionError::class.java) { checkFromOffsetZero(fromFive) }
    }

    @Test
    fun `planted negative - a cutter that takes size div 40 frames fails the size checks`() {
        val lenient = { p: ByteArray -> List(p.size / 40) { i -> p.copyOfRange(i * 40, (i + 1) * 40) } }
        // Same assertions as the real size test below: 120 B must give no frame.
        assertThrows(AssertionError::class.java) { assertEquals(emptyList<ByteArray>(), lenient(ByteArray(120))) }
    }

    @Test
    fun `200 B gives 5 frames`() {
        val packets = Lc3Packets()
        val out = packets.frames(packet(trailer = 0))
        assertEquals(5, out.size)
        assertTrue(out.all { it.size == 40 })
        assertEquals(0, packets.dropped)
    }

    @Test
    fun `39 B, 120 B, 0 B and other sizes give no frame and count one drop each`() {
        val packets = Lc3Packets()
        val sizes = listOf(39, 120, 0, 199, 201, 204, 206, 400)
        sizes.forEachIndexed { n, size ->
            assertEquals(emptyList<ByteArray>(), packets.frames(ByteArray(size)), "size $size")
            assertEquals((n + 1).toLong(), packets.dropped, "after size $size")
        }
    }

    @Test
    fun `a good packet does not move the drop counter and frames are copies`() {
        val packets = Lc3Packets()
        packets.frames(ByteArray(7))
        val source = packet(trailer = 5)
        val out = packets.frames(source)
        out[0][0] = 99
        assertEquals(1, source[0].toInt())
        assertEquals(1, packets.dropped)
    }

    private companion object {
        const val TRAILER_BASE = 0xA1
        const val BYTE_MASK = 0xFF
    }
}
