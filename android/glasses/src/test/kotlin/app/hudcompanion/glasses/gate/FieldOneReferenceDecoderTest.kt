// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * The gate against a second reader of the same bytes: a decoder that keeps 32 bits of every tag, length and value and
 * lets the last field 1 win (protobuf-java's CodedInputStream rules). Whenever the gate names a command, that decoder
 * must read the same one; where the two could differ the gate has to deny.
 */
class FieldOneReferenceDecoderTest {
    private class ReferenceDecoder(
        private val bytes: ByteArray,
    ) {
        private var pos = 0
        private var last: Int? = null

        /** readRawVarint32: up to 10 bytes are consumed, only the low 32 bits are kept. */
        @Suppress("ReturnCount") // truncated, finished, over-long: three exits
        private fun varint32(): Int? {
            var result = 0L
            for (i in 0 until MAX_VARINT_BYTES) {
                if (pos >= bytes.size) return null
                val b = bytes[pos++].toInt() and 0xFF
                if (i < INT_VARINT_BYTES) result = result or ((b and 0x7F).toLong() shl (7 * i))
                if (b < 0x80) return result.toInt()
            }
            return null
        }

        private fun skip(count: Int): Boolean {
            val fits = count >= 0 && count <= bytes.size - pos
            if (fits) pos += count
            return fits
        }

        /** One field; false when the decoder rejects it. */
        @Suppress("ReturnCount") // truncated tag, tag 0, truncated value: one exit each
        private fun field(): Boolean {
            val tag = varint32() ?: return false
            if (tag == 0) return false
            val wire = tag and 7
            if (wire != 0) return skipOther(wire)
            val value = varint32() ?: return false
            if (tag ushr 3 == 1) last = value
            return true
        }

        private fun skipOther(wire: Int): Boolean =
            when (wire) {
                1 -> skip(8)
                2 -> varint32()?.let { skip(it) } ?: false
                5 -> skip(4)
                else -> false
            }

        /** The last value of field 1, null when the decoder rejects the message (or has no field 1). */
        fun command(): Int? {
            while (pos < bytes.size) {
                if (!field()) return null
            }
            return last
        }
    }

    private val fragments: List<IntArray> =
        listOf(
            intArrayOf(0x08, 0x04),
            intArrayOf(0x08, 0x06),
            intArrayOf(0x88, 0x00),
            intArrayOf(0x88, 0x80, 0x00),
            intArrayOf(0x88, 0x80, 0x80, 0x80, 0x00),
            intArrayOf(0x88, 0x80, 0x80, 0x80, 0x10),
            intArrayOf(0x88, 0x80, 0x80, 0x80, 0x7F),
            intArrayOf(0x80, 0x80, 0x80, 0x80, 0x10),
            intArrayOf(0x10, 0x06),
            intArrayOf(0x90, 0x80, 0x80, 0x80, 0x00),
            intArrayOf(0x12, 0x00),
            intArrayOf(0x12, 0x02, 0x08, 0x06),
            intArrayOf(0x12, 0x80, 0x80, 0x80, 0x80, 0x10),
            intArrayOf(0x09, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            intArrayOf(0x0D, 0x00, 0x00, 0x00),
            intArrayOf(0x15, 0x01, 0x02, 0x03, 0x04),
            intArrayOf(0xFF, 0xFF, 0xFF, 0xFF, 0x0F),
            intArrayOf(0xF8, 0xFF, 0xFF, 0xFF, 0x0F),
            intArrayOf(0x00),
            intArrayOf(0x06),
            intArrayOf(0x80),
            intArrayOf(0x0B),
        )

    private fun sample(random: Random): ByteArray {
        val parts = mutableListOf(0x08, 0x04)
        repeat(random.nextInt(0, 5)) {
            if (random.nextInt(4) == 0) {
                parts += random.nextInt(256)
            } else {
                parts += fragments[random.nextInt(fragments.size)].toList()
            }
        }
        return ByteArray(parts.size) { parts[it].toByte() }
    }

    @Test
    fun `whenever the gate names a command a 32-bit protobuf decoder reads the same one`() {
        val random = Random(0x31E)
        var named = 0
        val disagreements = mutableListOf<String>()
        repeat(SAMPLES) {
            val payload = sample(random)
            val gate = FieldOne.command(payload)
            if (gate >= 0) {
                named++
                val reference = ReferenceDecoder(payload).command()
                if (reference != null && reference != gate) {
                    disagreements += payload.joinToString(" ") { Integer.toHexString(it.toInt() and 0xFF) } +
                        " gate=$gate reference=$reference"
                }
            }
        }
        assertTrue(named > SAMPLES / 20, "only $named of $SAMPLES samples were named, the sampler is too hostile")
        assertEquals(emptyList<String>(), disagreements.take(5))
    }

    @Test
    fun `the reference decoder sees the widened tag that the gate refuses`() {
        val payload = byteArrayOf(0x08, 0x04, 0x88.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10, 0x06)
        assertEquals(6, ReferenceDecoder(payload).command())
        assertEquals(-1, FieldOne.command(payload))
    }

    private companion object {
        const val SAMPLES = 300_000
        const val MAX_VARINT_BYTES = 10
        const val INT_VARINT_BYTES = 5
    }
}
