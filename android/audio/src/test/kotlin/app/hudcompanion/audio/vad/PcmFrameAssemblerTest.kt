// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.vad

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Silero takes 512-sample windows; the glasses' decoder gives 160-sample frames (10 ms, 320 bytes). */
class PcmFrameAssemblerTest {
    private fun pcm(samples: IntArray): ByteArray =
        ByteArray(samples.size * 2).also { b ->
            samples.forEachIndexed { i, s ->
                b[2 * i] = (s and 0xff).toByte()
                b[2 * i + 1] = (s shr 8).toByte()
            }
        }

    @Test
    fun `ten 10 ms frames give three 512-sample windows in order and keep the rest for the next one`() {
        val assembler = PcmFrameAssembler()
        val windows = mutableListOf<FloatArray>()
        repeat(10) { n -> assembler.push(pcm(IntArray(160) { n * 160 + it })) { windows += it } }
        assertEquals(3, windows.size)
        windows.forEachIndexed { w, window ->
            assertEquals(512, window.size)
            assertEquals((w * 512) / 32768f, window[0])
            assertEquals((w * 512 + 511) / 32768f, window[511])
        }
        val next = mutableListOf<FloatArray>()
        assembler.push(pcm(IntArray(512 - 64))) { next += it }
        assertEquals(1, next.size, "64 samples were left over from 1600")
        assertEquals((3 * 512) / 32768f, next[0][0])
    }

    @Test
    fun `a sample split over two chunks keeps its dangling byte and full scale maps to -1 and almost 1`() {
        val assembler = PcmFrameAssembler(4)
        val out = mutableListOf<FloatArray>()
        val bytes = pcm(intArrayOf(-32768, 32767, -1, 256))
        assembler.push(bytes.copyOfRange(0, 3)) { out += it }
        assembler.push(bytes.copyOfRange(3, 8)) { out += it }
        assertEquals(1, out.size)
        assertArrayEquals(floatArrayOf(-1f, 32767 / 32768f, -1 / 32768f, 256 / 32768f), out[0])
    }

    @Test
    fun `clear drops a half window and a dangling byte`() {
        val assembler = PcmFrameAssembler(2)
        val out = mutableListOf<FloatArray>()
        assembler.push(byteArrayOf(1, 0, 7)) { out += it }
        assembler.clear()
        assembler.push(pcm(intArrayOf(5, 6))) { out += it }
        assertArrayEquals(floatArrayOf(5 / 32768f, 6 / 32768f), out.single())
    }
}
