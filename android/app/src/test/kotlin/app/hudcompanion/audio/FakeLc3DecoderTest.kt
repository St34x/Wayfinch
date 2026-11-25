// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.444: the fake obeys the [Lc3Decoder] contract, so adapters can be tested on it. */
class FakeLc3DecoderTest {
    private fun frame(first: Int) = ByteArray(Lc3Packets.FRAME_BYTES) { if (it == 0) first.toByte() else 0 }

    @Test
    fun `a frame decodes to 320 B of s16le whose samples carry the first byte`() {
        val pcm = FakeLc3Decoder().decode(frame(0xC8))
        assertEquals(Lc3Decoder.PCM_BYTES_PER_FRAME, pcm?.size)
        val samples = pcm?.toList()?.chunked(2)?.map { (lo, hi) -> (lo.toInt() and 0xFF) or (hi.toInt() shl 8) }
        assertEquals(List(160) { 0xC8 }, samples)
    }

    @Test
    fun `framing and decoding chain 5 frames of a packet to 1600 B of PCM`() {
        val packet = ByteArray(Lc3Packets.PACKET_BYTES) { (it / Lc3Packets.FRAME_BYTES + 1).toByte() }
        val decoder = FakeLc3Decoder()
        val pcm = Lc3Packets().frames(packet).mapNotNull(decoder::decode)
        assertEquals(5, pcm.size)
        assertEquals(1600, pcm.sumOf { it.size })
        assertEquals(listOf(1, 2, 3, 4, 5), pcm.map { it[0].toInt() })
    }

    @Test
    fun `the listed call numbers return null and every call is recorded`() {
        val decoder = FakeLc3Decoder(failAt = setOf(1))
        assertTrue(decoder.decode(frame(1)) != null)
        assertNull(decoder.decode(frame(2)))
        assertTrue(decoder.decode(frame(3)) != null)
        assertEquals(listOf(1, 2, 3), decoder.decoded.map { it[0].toInt() })
    }

    @Test
    fun `a frame of another size is refused and nothing is recorded`() {
        val decoder = FakeLc3Decoder()
        assertThrows(IllegalArgumentException::class.java) { decoder.decode(ByteArray(39)) }
        assertThrows(IllegalArgumentException::class.java) { decoder.decode(ByteArray(41)) }
        assertEquals(0, decoder.decoded.size)
    }

    @Test
    fun `after close decode throws and closed is true`() {
        val decoder = FakeLc3Decoder()
        assertEquals(false, decoder.closed)
        decoder.close()
        assertTrue(decoder.closed)
        assertThrows(IllegalStateException::class.java) { decoder.decode(frame(1)) }
    }

    @Test
    fun `the fake lives in test sources only, so no APK carries it`() {
        val mains =
            androidRoot
                .listFiles()
                .orEmpty()
                .map { File(it, "src/main") }
                .filter { it.isDirectory }
        assertTrue(mains.isNotEmpty(), "no module main source set found under $androidRoot")
        val shipped = mains.flatMap { main -> main.walk().filter { it.name == "FakeLc3Decoder.kt" }.toList() }
        assertEquals(emptyList<File>(), shipped)
    }
}
