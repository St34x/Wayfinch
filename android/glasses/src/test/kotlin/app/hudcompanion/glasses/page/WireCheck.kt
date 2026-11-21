// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

/**
 * Decodes the inner message of an EvenHub frame the way the glasses read it: an image fragment (`0xE0:3`, outer
 * field 5) and a text update (`0xE0:5`, outer field 9) must name a container the declaration made, an image fragment
 * with compress mode 0. [problem] is null for a frame that holds.
 */
internal object WireCheck {
    private const val IMAGE_DATA = 3
    private const val TEXT_UPDATE = 5
    private const val IMAGE_FIELD = 5
    private const val TEXT_FIELD = 9
    private const val ID_FIELD = 1
    private const val COMPRESS_FIELD = 5

    fun problem(
        command: Int,
        payload: ByteArray,
        texts: Set<Int>,
        images: Set<Int>,
    ): String? {
        val isImage = command == IMAGE_DATA
        val fields = innerFields(payload, if (isImage) IMAGE_FIELD else TEXT_FIELD)
        val id = (fields[ID_FIELD] as? Long)?.toInt()
        val known = if (isImage) images else texts
        return when {
            command !in setOf(IMAGE_DATA, TEXT_UPDATE) -> "not a content frame: $command"
            id == null -> "no container id in 0xE0:$command"
            id !in known -> "0xE0:$command for container $id, the declaration made $known"
            isImage && compress(fields) != 0L -> "image fragment with a compress mode"
            else -> null
        }
    }

    private fun innerFields(
        payload: ByteArray,
        field: Int,
    ): Map<Int, Any> = (Cursor(payload).fields()[field] as? ByteArray)?.let { Cursor(it).fields() }.orEmpty()

    private fun compress(fields: Map<Int, Any>): Long = fields[COMPRESS_FIELD] as? Long ?: 0L

    /** A protobuf reader over [bytes]: varints, length-delimited fields, and the fixed-width fields it skips. */
    private class Cursor(
        private val bytes: ByteArray,
    ) {
        private var at = 0

        /** The first occurrence of each top-level field: a varint as Long, a length-delimited field as its bytes. */
        fun fields(): Map<Int, Any> {
            val found = LinkedHashMap<Int, Any>()
            while (at < bytes.size) {
                val tag = varint()
                val field = (tag shr FIELD_SHIFT).toInt()
                val value = value((tag and WIRE_MASK).toInt()) ?: break
                if (value != SKIPPED) found.putIfAbsent(field, value)
            }
            return found
        }

        private fun value(wire: Int): Any? =
            when (wire) {
                WIRE_VARINT -> varint()
                WIRE_LENGTH -> length()
                WIRE_FIXED64 -> skip(BYTES_FIXED64)
                WIRE_FIXED32 -> skip(BYTES_FIXED32)
                else -> null
            }

        private fun length(): ByteArray {
            val count = varint().toInt()
            val part = bytes.copyOfRange(at, minOf(bytes.size, at + count))
            at += count
            return part
        }

        private fun skip(count: Int): Any {
            at += count
            return SKIPPED
        }

        private fun varint(): Long {
            var value = 0L
            var shift = 0
            while (at < bytes.size) {
                val b = bytes[at++].toInt() and BYTE_MASK
                value = value or ((b and LOW_BITS).toLong() shl shift)
                if (b and MORE_BIT == 0) break
                shift += GROUP_BITS
            }
            return value
        }
    }

    private val SKIPPED = Any()
    private const val LOW_BITS = 0x7F
    private const val MORE_BIT = 0x80
    private const val BYTE_MASK = 0xFF
    private const val GROUP_BITS = 7
    private const val WIRE_MASK = 7L
    private const val FIELD_SHIFT = 3
    private const val WIRE_VARINT = 0
    private const val WIRE_FIXED64 = 1
    private const val WIRE_LENGTH = 2
    private const val WIRE_FIXED32 = 5
    private const val BYTES_FIXED64 = 8
    private const val BYTES_FIXED32 = 4
}
