// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import java.io.ByteArrayOutputStream

/** The protobuf writer of the Even AI builders: varint and length-delimited fields only. */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    /** A varint field; a zero value is left out (proto3). */
    fun varint(
        field: Int,
        value: Long,
    ): ProtoWriter = if (value == 0L) this else raw(tag(field, WIRE_VARINT)).raw(value)

    /** A varint field written even when zero (the package head: command and magic). */
    fun always(
        field: Int,
        value: Long,
    ): ProtoWriter = raw(tag(field, WIRE_VARINT)).raw(value)

    /** A length-delimited field; an empty one is left out unless [keepEmpty]. */
    fun message(
        field: Int,
        data: ByteArray,
        keepEmpty: Boolean = false,
    ): ProtoWriter {
        if (data.isNotEmpty() || keepEmpty) {
            raw(tag(field, WIRE_LENGTH)).raw(data.size.toLong())
            out.write(data)
        }
        return this
    }

    fun bytes(): ByteArray = out.toByteArray()

    /** A protobuf FLOAT field (wire type 5: four bytes, little-endian IEEE 754), written even when zero. */
    fun float32(
        field: Int,
        value: Float,
    ): ProtoWriter {
        raw(tag(field, WIRE_FIXED32))
        val bits = value.toRawBits()
        repeat(FLOAT_BYTES) { out.write((bits ushr (it * Byte.SIZE_BITS)) and BYTE_MASK) }
        return this
    }

    private fun tag(
        field: Int,
        wire: Int,
    ): Long = ((field shl FIELD_SHIFT) or wire).toLong()

    private fun raw(value: Long): ProtoWriter {
        var rest = value
        while (rest and GROUP_MASK.inv() != 0L) {
            out.write(((rest and GROUP_MASK) or MORE_BIT).toInt())
            rest = rest ushr GROUP_BITS
        }
        out.write(rest.toInt())
        return this
    }

    private companion object {
        const val FIELD_SHIFT = 3
        const val WIRE_VARINT = 0
        const val WIRE_LENGTH = 2
        const val WIRE_FIXED32 = 5
        const val FLOAT_BYTES = 4
        const val BYTE_MASK = 0xFF
        const val GROUP_MASK = 0x7FL
        const val MORE_BIT = 0x80L
        const val GROUP_BITS = 7
    }
}
