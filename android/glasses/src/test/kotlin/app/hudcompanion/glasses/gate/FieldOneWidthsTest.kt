// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Tag, value and length widths of the field-1 walk, at each limit and one past it. */
class FieldOneWidthsTest {
    private val none = -1
    private val ten = IntArray(9) { 0xFF } + 0x01 // a 10-byte varint (the largest the walk skips)
    private val eleven = IntArray(10) { 0xFF } + 0x01 // one byte too many

    private fun row(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun check(rows: List<Pair<Int, IntArray>>) {
        for ((expected, values) in rows) {
            val hex = values.joinToString(" ") { Integer.toHexString(it) }
            assertEquals(expected, FieldOne.command(row(*values)), "payload $hex")
        }
    }

    @Test
    fun `a tag is read as 32 bits - the largest one is skipped and anything wider is refused`() {
        check(
            listOf(
                4 to intArrayOf(0x08, 0x04, 0xF8, 0xFF, 0xFF, 0xFF, 0x0F, 0x00), // tag 0xFFFFFFF8: field 2^29-1, wire 0
                none to intArrayOf(0x08, 0x04, 0x88, 0x80, 0x80, 0x80, 0x10, 0x06), // tag 2^32 + 8
                none to intArrayOf(0x08, 0x04, 0x88, 0x80, 0x80, 0x80, 0x7F, 0x06), // fifth byte 0x7F
                none to intArrayOf(0x08, 0x04, 0x88, 0x80, 0x80, 0x80, 0x80, 0x00, 0x06), // still continued after 5
            ),
        )
    }

    @Test
    fun `a non-minimal tag is the same field - a second field 1 hides in none of its encodings`() {
        check(
            listOf(
                none to intArrayOf(0x08, 0x04, 0x88, 0x00, 0x06), // two-byte tag 8 = field 1
                none to intArrayOf(0x08, 0x04, 0x88, 0x80, 0x80, 0x80, 0x00, 0x06), // five-byte tag 8
                4 to intArrayOf(0x08, 0x04, 0x90, 0x80, 0x80, 0x80, 0x00, 0x06), // five-byte tag 0x10 = field 2
            ),
        )
    }

    @Test
    fun `field number 0 is refused with every wire type`() {
        for (tag in listOf(0x00, 0x01, 0x02, 0x05)) {
            check(listOf(none to intArrayOf(0x08, 0x04, tag, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)))
        }
    }

    @Test
    fun `the command must be a varint of at most 5 bytes that fits an Int`() {
        check(
            listOf(
                Int.MAX_VALUE to intArrayOf(0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0x07),
                none to intArrayOf(0x08, 0x80, 0x80, 0x80, 0x80, 0x08), // 2^31
                none to intArrayOf(0x08, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F), // 2^32 - 1
                none to intArrayOf(0x08, 0x84, 0x80, 0x80, 0x80, 0x10), // 2^32 + 4: the low 32 bits alone read as 4
                none to intArrayOf(0x08, 0x80, 0x80, 0x80, 0x80, 0x80, 0x00), // continued after the fifth byte
                none to intArrayOf(0x08, *ten), // -1 as a 64-bit value
                4 to intArrayOf(0x08, 0x84, 0x80, 0x80, 0x80, 0x00), // non-minimal 4, as a protobuf decoder reads it
                none to intArrayOf(0x08),
                none to intArrayOf(0x08, 0x04, 0x08),
            ),
        )
    }

    @Test
    fun `a second field 1 is refused whatever its value or wire type`() {
        check(
            listOf(
                none to intArrayOf(0x08, 0x04, 0x08, 0x04), // same value
                none to intArrayOf(0x08, 0x04, 0x08, 0x06),
                none to intArrayOf(0x08, 0x04, 0x0A, 0x01, 0x04), // length-delimited
                none to intArrayOf(0x08, 0x04, 0x09, 0, 0, 0, 0, 0, 0, 0, 0), // fixed64
                none to intArrayOf(0x08, 0x04, 0x0D, 0, 0, 0, 0), // fixed32
            ),
        )
    }

    @Test
    fun `a length is read in full - 2^32 is not read as 0 and a short or long length is refused`() {
        check(
            listOf(
                4 to intArrayOf(0x08, 0x04, 0x12, 0x00),
                4 to intArrayOf(0x08, 0x04, 0x12, 0x02, 0xAA, 0xBB),
                none to intArrayOf(0x08, 0x04, 0x12, 0x03, 0xAA, 0xBB),
                none to intArrayOf(0x08, 0x04, 0x12, 0x80, 0x80, 0x80, 0x80, 0x10), // 2^32
                none to intArrayOf(0x08, 0x04, 0x12, 0x85, 0x80, 0x80, 0x80, 0x10, 0xAA), // 2^32 + 5
                none to intArrayOf(0x08, 0x04, 0x12, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F),
                none to intArrayOf(0x08, 0x04, 0x12, 0x80, 0x80, 0x80, 0x80, 0x80, 0x00), // 6-byte length
                none to intArrayOf(0x08, 0x04, 0x12),
                4 to intArrayOf(0x08, 0x04, 0x12, 0x02, 0x08, 0x06), // a field 1 inside a blob is not top level
            ),
        )
    }

    @Test
    fun `fixed-width fields and skipped varints must be complete`() {
        check(
            listOf(
                4 to intArrayOf(0x08, 0x04, 0x11, 1, 2, 3, 4, 5, 6, 7, 8),
                none to intArrayOf(0x08, 0x04, 0x11, 1, 2, 3, 4, 5, 6, 7),
                4 to intArrayOf(0x08, 0x04, 0x15, 1, 2, 3, 4),
                none to intArrayOf(0x08, 0x04, 0x15, 1, 2, 3),
                4 to intArrayOf(0x08, 0x04, 0x18, *ten),
                none to intArrayOf(0x08, 0x04, 0x18, *eleven), // 11 bytes
                none to intArrayOf(0x08, 0x04, 0x80),
            ),
        )
    }

    @Test
    fun `the payload must start with the field 1 tag - a field 1 later in the payload does not count`() {
        check(
            listOf(
                none to intArrayOf(0x10, 0x06, 0x08, 0x04), // field 2 first
                none to intArrayOf(0x12, 0x00, 0x08, 0x04), // an empty blob first
                none to intArrayOf(0x00, 0x08, 0x04),
                none to intArrayOf(0x88, 0x00, 0x04), // field 1 as a two-byte tag
                none to intArrayOf(0x04, 0x08, 0x04),
            ),
        )
    }

    @Test
    fun `group wire types are refused on every field`() {
        for (tag in listOf(0x0B, 0x0C, 0x13, 0x14, 0x0E, 0x0F, 0x16, 0x17)) {
            check(listOf(none to intArrayOf(0x08, 0x04, tag, 0x00)))
        }
    }
}
