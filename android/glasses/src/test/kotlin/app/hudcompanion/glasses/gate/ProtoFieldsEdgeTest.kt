// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Hostile and truncated bytes at the strict one-level protobuf reader: anything odd gives null, never a half read. */
class ProtoFieldsEdgeTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun read(vararg values: Int): List<ProtoField>? = ProtoFields.read(bytes(*values))

    private val max9 = IntArray(9) { 0xFF }

    @Test
    fun `a length that runs past the message gives null, whatever the declared size`() {
        assertNull(read(0x1A, 0x03, 0x01, 0x02), "one byte short")
        assertNull(read(0x1A, 0x7F), "127 declared, none present")
        assertNull(read(0x1A, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 0x01), "4 GiB declared")
        assertNull(read(0x1A, *max9, 0x01), "length -1 (the widest varint)")
        val exact = checkNotNull(read(0x1A, 0x02, 0x01, 0x02)).single()
        assertEquals(2, checkNotNull(exact.bytes).size, "the exact length is read")
    }

    @Test
    fun `a varint with a tenth byte above one or an eleventh byte gives null`() {
        assertNull(read(0x08, *max9, 0x02), "tenth byte holds more than one bit")
        assertNull(read(0x08, *IntArray(10) { 0x80 }, 0x01), "eleven continued bytes")
        assertNull(read(0x08, *max9, 0x01, 0x00), "a legal widest varint, then a zero tag")
        val widest = checkNotNull(read(0x08, *max9, 0x01)).single()
        assertEquals(-1L, widest.value, "the widest legal varint reads as 64 one-bits")
    }

    @Test
    fun `a truncated tag or value gives null and the fields before it are not returned`() {
        assertNull(read(0x08), "tag without value")
        assertNull(read(0x08, 0x80), "value still continued at the end")
        assertNull(read(0x80), "tag still continued at the end")
        assertNull(read(0x08, 0x01, 0x10), "good field, then a cut one")
        assertNull(read(0x08, 0x01, 0x1A), "good field, then a length field without length")
        assertEquals(emptyList<ProtoField>(), read(), "an empty message is zero fields")
    }

    @Test
    fun `wire types other than varint and length, field number 0 and a six byte tag give null`() {
        assertNull(read(0x09, 0, 0, 0, 0, 0, 0, 0, 0), "fixed64")
        assertNull(read(0x0D, 0, 0, 0, 0), "fixed32")
        assertNull(read(0x0B, 0x0C), "start and end group")
        assertNull(read(0x0F), "wire type 7")
        assertNull(read(0x00, 0x01), "field number 0")
        assertNull(read(0x88, 0x80, 0x80, 0x80, 0x80, 0x01, 0x01), "six byte tag")
        assertNull(read(0x80, 0x80, 0x80, 0x80, 0x10, 0x01), "field number 2^29")
        val top = checkNotNull(read(0xF8, 0xFF, 0xFF, 0xFF, 0x0F, 0x01)).single()
        assertEquals(536870911, top.number, "field number 2^29-1 is the last legal one")
    }

    @Test
    fun `unknown field numbers are read in order and kept, empty length fields included`() {
        val fields = checkNotNull(read(0x08, 0x01, 0xA2, 0x06, 0x00, 0xC8, 0x01, 0x05, 0x1A, 0x01, 0x7E))
        assertEquals(listOf(1, 100, 25, 3), fields.map { it.number })
        assertEquals(0, checkNotNull(fields[1].bytes).size, "field 100 is an empty length field")
        assertEquals(5L, fields[2].value)
        assertEquals(0x7E, checkNotNull(fields[3].bytes).single().toInt())
    }
}
