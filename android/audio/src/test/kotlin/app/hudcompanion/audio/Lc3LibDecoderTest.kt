// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** T1.453: the S42 decoder wrapper on the T1.452 [Lc3Decoder] contract, over a fake native library. */
class Lc3LibDecoderTest {
    private class FakeNative(
        val handle: Long = 7L,
        var answer: (ByteArray) -> ByteArray? = { f -> ByteArray(Lc3Decoder.PCM_BYTES_PER_FRAME) { f[it % f.size] } },
    ) : Lc3Native {
        val frees = mutableListOf<Long>()
        val frames = mutableListOf<ByteArray>()

        override fun open(): Long = handle

        override fun decode(
            handle: Long,
            frame: ByteArray,
        ): ByteArray? {
            frames += frame
            return answer(frame)
        }

        override fun free(handle: Long) {
            frees += handle
        }
    }

    /** A 205 B mic packet in layout V1: 5 frames of 40 B from byte 0, then a 5 B trailer (last byte: counter). */
    private fun packetV1(): ByteArray =
        ByteArray(Lc3Packets.PACKET_BYTES) { i -> if (i < 200) (i * 7 + 3).toByte() else (0xE0 + i - 200).toByte() }

    @Test
    fun `golden V1 - a 205 B packet gives 5 frames from byte 0 and 1600 B of PCM, the trailer is never decoded`() {
        val packet = packetV1()
        val native = FakeNative()
        val decoder = Lc3LibDecoder(native)
        val pcm = Lc3Packets().frames(packet).map { requireNotNull(decoder.decode(it)) }
        assertEquals(5, native.frames.size)
        native.frames.forEachIndexed { n, f -> assertArrayEquals(packet.copyOfRange(n * 40, n * 40 + 40), f) }
        assertEquals(List(5) { 320 }, pcm.map { it.size })
        assertEquals(1600, pcm.sumOf { it.size })
        assertEquals(5 * 160, pcm.sumOf { it.size } / 2)
    }

    @Test
    fun `the driver's 200 B form of the same packet decodes to the same 1600 B`() {
        val decoder = Lc3LibDecoder(FakeNative())
        val full = Lc3Packets().frames(packetV1()).map { requireNotNull(decoder.decode(it)) }
        val cut = Lc3Packets().frames(packetV1().copyOf(200)).map { requireNotNull(decoder.decode(it)) }
        assertArrayEquals(full.reduce(ByteArray::plus), cut.reduce(ByteArray::plus))
    }

    @Test
    fun `a native error or a PCM answer of the wrong size is null, a wrong frame size is a caller bug`() {
        val native = FakeNative()
        val decoder = Lc3LibDecoder(native)
        assertThrows<IllegalArgumentException> { decoder.decode(ByteArray(39)) }
        assertThrows<IllegalArgumentException> { decoder.decode(ByteArray(41)) }
        assertEquals(0, native.frames.size)
        native.answer = { null }
        assertNull(decoder.decode(ByteArray(40)))
        native.answer = { ByteArray(318) }
        assertNull(decoder.decode(ByteArray(40)))
    }

    @Test
    fun `close frees once and a frame after it is refused without a native call`() {
        val native = FakeNative()
        val decoder = Lc3LibDecoder(native)
        decoder.close()
        decoder.close()
        assertEquals(listOf(7L), native.frees)
        assertThrows<IllegalStateException> { decoder.decode(ByteArray(40)) }
        assertEquals(0, native.frames.size)
    }

    @Test
    fun `a decoder that does not open fails at construction, openOrNull gives null`() {
        assertThrows<IllegalStateException> { Lc3LibDecoder(FakeNative(handle = 0L)) }
        assertNull(Lc3LibDecoder.openOrNull { FakeNative(handle = 0L) })
    }

    @Test
    fun `on the JVM the real library does not load, so openOrNull gives null twice instead of throwing`() {
        assertNull(Lc3LibDecoder.openOrNull())
        assertNull(Lc3LibDecoder.openOrNull())
    }
}
