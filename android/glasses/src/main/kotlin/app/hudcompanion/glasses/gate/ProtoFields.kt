// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** One field of a message read by [ProtoFields]: a varint ([value]) or a length-delimited field ([bytes] not null). */
internal class ProtoField(
    val number: Int,
    val value: Long,
    val bytes: ByteArray?,
) {
    fun isVarint(field: Int): Boolean = number == field && bytes == null
}

/**
 * A strict reader of one protobuf message level, for the Even AI row ([NativeAiRow]) and the Even AI decoder: only
 * varint (wire 0) and length-delimited (wire 2) fields, a tag of at most 5 bytes with a field number in 1..2^29-1, a
 * varint of at most 10 bytes whose tenth byte holds one bit, a length inside the message. Anything else gives null,
 * so no caller acts on a half-read message.
 */
internal object ProtoFields {
    private const val MAX_TAG_BYTES = 5
    private const val MAX_VARINT_BYTES = 10
    private const val MAX_FIELD = (1L shl 29) - 1
    private const val FIELD_SHIFT = 3
    private const val WIRE_MASK = 7L
    private const val WIRE_VARINT = 0
    private const val WIRE_LENGTH = 2
    private const val BYTE_MASK = 0xFF
    private const val GROUP_MASK = 0x7F
    private const val GROUP_BITS = 7
    private const val MORE_BIT = 0x80
    private const val TOP_BYTE_MAX = 1

    fun read(message: ByteArray): List<ProtoField>? {
        val cursor = Cursor(message)
        val fields = ArrayList<ProtoField>()
        while (cursor.hasMore()) {
            fields += cursor.field() ?: return null
        }
        return fields
    }

    private class Cursor(
        private val bytes: ByteArray,
    ) {
        private var pos = 0

        fun hasMore(): Boolean = pos < bytes.size

        fun field(): ProtoField? {
            val tag = varint(MAX_TAG_BYTES)
            val number = tag?.let { it shr FIELD_SHIFT }
            if (tag == null || number == null || number !in 1..MAX_FIELD) return null
            return when ((tag and WIRE_MASK).toInt()) {
                WIRE_VARINT -> varint(MAX_VARINT_BYTES)?.let { ProtoField(number.toInt(), it, null) }
                WIRE_LENGTH -> lengthField(number.toInt())
                else -> null
            }
        }

        private fun lengthField(number: Int): ProtoField? {
            val length = varint(MAX_VARINT_BYTES)
            if (length == null || length < 0 || length > bytes.size - pos) return null
            val end = pos + length.toInt()
            val slice = bytes.copyOfRange(pos, end)
            pos = end
            return ProtoField(number, length, slice)
        }

        /** A varint of at most [maxBytes] bytes; null when truncated, still continued, or wider than 64 bits. */
        @Suppress("ReturnCount") // truncated, finished, over-long: three distinct exits
        private fun varint(maxBytes: Int): Long? {
            var result = 0L
            for (i in 0 until maxBytes) {
                if (pos >= bytes.size) return null
                val b = bytes[pos++].toInt() and BYTE_MASK
                if (i == MAX_VARINT_BYTES - 1 && b > TOP_BYTE_MAX) return null
                result = result or ((b and GROUP_MASK).toLong() shl (GROUP_BITS * i))
                if (b and MORE_BIT == 0) return result
            }
            return null
        }
    }
}
