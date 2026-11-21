// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * Reads the command of a frame payload: the varint of top-level protobuf field 1. The walk is strict, so that the gate
 * and a decoder that reads a tag as 32 bits (protobuf-java, Wire) read the same command: the payload starts with tag
 * 0x08, a tag fits 32 bits and has a field number above 0, field 1 occurs exactly once as a varint that fits an Int,
 * the other top-level fields are skipped by wire type 0, 1, 2 or 5, and anything else (group wire types, a truncated
 * field, an over-long varint, a wider tag, field number 0) gives -1.
 */
internal object FieldOne {
    private const val NONE = -1
    private const val FIELD_ONE_TAG: Byte = 0x08
    private const val FIELD_ONE = 1L
    private const val MAX_TAG_BYTES = 5
    private const val MAX_TAG = 0xFFFFFFFFL // a tag is 32 bits for a JVM protobuf decoder
    private const val MAX_VARINT_BYTES = 10
    private const val WIRE_MASK = 7L
    private const val FIELD_SHIFT = 3
    private const val WIRE_VARINT = 0
    private const val WIRE_FIXED64 = 1
    private const val WIRE_LENGTH = 2
    private const val WIRE_FIXED32 = 5
    private const val BYTES_FIXED64 = 8L
    private const val BYTES_FIXED32 = 4L
    private const val BYTE_MASK = 0xFF
    private const val GROUP_MASK = 0x7F
    private const val GROUP_BITS = 7
    private const val MORE_BIT = 0x80

    @Suppress("ReturnCount") // one early exit per malformed case keeps the walk flat
    fun command(payload: ByteArray): Int {
        if (payload.isEmpty() || payload[0] != FIELD_ONE_TAG) return NONE
        val reader = Reader(payload)
        var command = NONE
        while (reader.hasMore()) {
            val tag = reader.varint(MAX_TAG_BYTES) ?: return NONE
            if (tag > MAX_TAG || tag shr FIELD_SHIFT == 0L) return NONE
            val wire = (tag and WIRE_MASK).toInt()
            if (tag shr FIELD_SHIFT == FIELD_ONE) {
                command = readCommand(reader, wire, command)
                if (command == NONE) return NONE
            } else if (!reader.skip(wire)) {
                return NONE
            }
        }
        return command
    }

    /** The value of a field 1 that is a varint fitting an Int and not a second field 1 ([seen] != NONE); else NONE. */
    private fun readCommand(
        reader: Reader,
        wire: Int,
        seen: Int,
    ): Int {
        val value = reader.varint(MAX_TAG_BYTES)
        val valid = seen == NONE && wire == WIRE_VARINT && value != null && value <= Int.MAX_VALUE
        return if (valid) value.toInt() else NONE
    }

    private class Reader(
        private val bytes: ByteArray,
    ) {
        private var pos = 0

        fun hasMore(): Boolean = pos < bytes.size

        /** A varint of at most [maxBytes] bytes, or null when truncated or still continued after the last byte. */
        @Suppress("ReturnCount") // truncated, finished, over-long: three distinct exits
        fun varint(maxBytes: Int): Long? {
            var result = 0L
            for (i in 0 until maxBytes) {
                if (pos >= bytes.size) return null
                val b = bytes[pos++].toInt() and BYTE_MASK
                result = result or ((b and GROUP_MASK).toLong() shl (GROUP_BITS * i))
                if (b and MORE_BIT == 0) return result
            }
            return null
        }

        fun skip(wire: Int): Boolean =
            when (wire) {
                WIRE_VARINT -> varint(MAX_VARINT_BYTES) != null
                WIRE_FIXED64 -> advance(BYTES_FIXED64)
                WIRE_FIXED32 -> advance(BYTES_FIXED32)
                WIRE_LENGTH -> varint(MAX_TAG_BYTES)?.let { advance(it) } ?: false
                else -> false
            }

        private fun advance(count: Long): Boolean {
            val fits = count <= bytes.size - pos
            if (fits) pos += count.toInt()
            return fits
        }
    }
}
