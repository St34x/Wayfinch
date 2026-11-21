// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * The one content-free log line of an inbound `0x07` frame (T1.458): the arm, the command, the status / type / count of
 * the sub-message the decoder reads, the magic (field 2, a request id), the byte count, and every field the decoder
 * does not read (top level and inside the sub-message) as `number:w<wire type>:<length in bytes>`. Never a field's
 * value and never a byte of text: an echoed ASK or REPLY shows its field numbers and sizes only. One exception
 * (T1.460): the glasses' COMM_RSP (cmd 161, sub-message field 12, the firmware's answer to each frame we send) shows
 * its inner fields as `rsp=<number>:<varint value>` (command ids and result codes, no text); an inner
 * length-delimited field keeps the size-only shape.
 */
internal object NativeAiFrameLine {
    private const val MAGIC = 2
    private const val VARINT_BITS = 7
    private const val COMM_RSP = 161

    /** The sub-message field of each command of the catalogue (2026-11-13 section 1); EVENT is found by the decoder. */
    @Suppress("MagicNumber") // the numbers are the data of the table
    private val subField = mapOf(1 to 3, 3 to 5, 4 to 6, 5 to 7, 6 to 8, 7 to 9, 9 to 11, 10 to 13, COMM_RSP to 12)
    private val valueName =
        mapOf(NativeAiCommand.CTRL to "status", NativeAiCommand.EVENT to "sub", NativeAiCommand.HEARTBEAT to "count")

    fun of(
        arm: String,
        payload: ByteArray,
    ): String {
        val head = "nativeai: in arm=$arm"
        val fields = ProtoFields.read(payload) ?: return "$head cmd=-1 bytes=${payload.size} malformed"
        val command = NativeAiDecoder.commandOf(fields) ?: -1
        val sub = NativeAiDecoder.subOf(command, fields) ?: fields.firstOrNull { it.number == subField[command] }
        val commandField = fields.firstOrNull().takeIf { command >= 0 }
        val parts =
            listOf(
                "$head cmd=$command",
                valuePart(command, sub),
                "magic=${NativeAiDecoder.magicOf(fields)}",
                "bytes=${payload.size}",
                shapesPart("unknown", fields.filterNot { it === commandField || it.isVarint(MAGIC) || it === sub }),
                shapesPart("inner_unknown", innerUnknown(command, sub)),
                responsePart(command, sub),
            )
        return parts.filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun valuePart(
        command: Int,
        sub: ProtoField?,
    ): String {
        val name = valueName[command]
        val value = sub?.bytes?.let(NativeAiDecoder::innerValue)
        return if (name == null || value == null) "" else "$name=$value"
    }

    private fun innerUnknown(
        command: Int,
        sub: ProtoField?,
    ): List<ProtoField> {
        val raw = sub?.bytes
        if (command !in valueName || raw == null) return emptyList()
        val inner = ProtoFields.read(raw).orEmpty()
        return inner.filter { it.number != 1 }
    }

    /** COMM_RSP only: `rsp=1:9,2:0` (varint values), a length-delimited inner field by shape, `rsp=?` if unreadable. */
    private fun responsePart(
        command: Int,
        sub: ProtoField?,
    ): String {
        val raw = sub?.bytes?.takeIf { command == COMM_RSP }
        val inner = raw?.let(ProtoFields::read)
        return when {
            raw == null -> ""
            inner == null -> "rsp=?"
            else -> "rsp=" + inner.joinToString(",") { if (it.bytes == null) "${it.number}:${it.value}" else shape(it) }
        }
    }

    private fun shapesPart(
        name: String,
        fields: List<ProtoField>,
    ): String = if (fields.isEmpty()) "" else "$name=" + fields.joinToString(",", transform = ::shape)

    private fun shape(field: ProtoField): String {
        val bytes = field.bytes ?: return "${field.number}:w0:${varintSize(field.value)}"
        return "${field.number}:w2:${bytes.size}"
    }

    /** The bytes a varint of [value] (unsigned) takes on the wire. */
    private fun varintSize(value: Long): Int {
        var rest = value ushr VARINT_BITS
        var size = 1
        while (rest != 0L) {
            rest = rest ushr VARINT_BITS
            size++
        }
        return size
    }
}
