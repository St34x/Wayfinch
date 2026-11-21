// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * The native AI window rows of the gate (service `0x07`, T1.430a), in one place, written for the product from the row
 * shapes of security note SEC-439 section 3 (the spike rows are not reused). A frame of at most 600 bytes passes
 * only as the AI data package `{1 command, 2 magic, <sub-message>}` in that order and nothing else, with the one
 * sub-message of its command: CTRL (1, field 3) exactly `08 02` (ENTER) or `08 03` (EXIT), never `08 01` (WAKE_UP is
 * the glasses' frame, B-43); VAD_INFO (2, field 4) exactly `08 02` (VAD_END, T1.461); ASK (3, field 5) and REPLY
 * (5, field 7) with
 * text field 4 (required, 1..512 bytes of valid UTF-8; empty only in a REPLY whose fTextEnd is 1, the end frame of the
 * answer), optional cmdCnt field 1 = 0, streamEnable field 2 and fTextEnd field 6 in {0, 1}, each at most once (T1.461:
 * the reference's `08 00 10 00 22 L text`); ANALYSE (4, field 6) empty; PROMPT (7, field 9) exactly `08 t`, t in {1,
 * 2, 3, 7, 8}; HEARTBEAT (9, field 11) one varint count 0..2^31-1. SKILL (6) and CONFIG (10, would switch the "Hey
 * Even" wake word off; operator: it stays on) are denied by name ([DENIED]); every other command is denied.
 */
internal object NativeAiRow {
    const val SERVICE = 0x07
    const val MAX_TEXT_BYTES = 512
    private const val MAX_PAYLOAD = 600
    private const val CTRL = 1
    private const val VAD_INFO = 2
    private const val ASK = 3
    private const val ANALYSE = 4
    private const val REPLY = 5
    private const val PROMPT = 7
    private const val HEARTBEAT = 9
    private const val CMD_CNT = 1
    private const val STREAM_ENABLE = 2
    private const val TEXT = 4
    private const val TEXT_END = 6
    private const val VALUE_TAG = 0x08
    private const val MAGIC = 2
    private const val TOP_FIELDS = 3
    private const val SKILL = 6
    private const val CONFIG = 10
    private const val CTRL_SUB = 3
    private const val VAD_SUB = 4
    private const val ASK_SUB = 5
    private const val ANALYSE_SUB = 6
    private const val REPLY_SUB = 7
    private const val PROMPT_SUB = 9
    private const val HEARTBEAT_SUB = 11

    /** Command -> the field number of its one sub-message (catalogue 2026-11-13 section 1). */
    private val subField =
        mapOf(
            CTRL to CTRL_SUB,
            VAD_INFO to VAD_SUB,
            ASK to ASK_SUB,
            ANALYSE to ANALYSE_SUB,
            REPLY to REPLY_SUB,
            PROMPT to PROMPT_SUB,
            HEARTBEAT to HEARTBEAT_SUB,
        )

    @Suppress("MagicNumber") // the numbers are the data of the table: ENTER/EXIT, VAD_END and the five error screens
    private val oneByteValues = mapOf(CTRL to setOf(2, 3), VAD_INFO to setOf(2), PROMPT to setOf(1, 2, 3, 7, 8))

    /** The allowed commands of service `0x07`. */
    val COMMANDS: Set<Int> = subField.keys

    /** SKILL and CONFIG: denied by name. */
    val DENIED: Set<Int> = setOf(SKILL, CONFIG)

    /** True unless [serviceId] is `0x07` and [payload] is not exactly one of the frames described above. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean = serviceId != SERVICE || isRowFrame(command, payload)

    private fun isRowFrame(
        command: Int,
        payload: ByteArray,
    ): Boolean {
        val sub = subField[command]
        val fields = if (payload.size <= MAX_PAYLOAD) ProtoFields.read(payload) else null
        val shaped =
            sub != null &&
                fields != null &&
                fields.size == TOP_FIELDS &&
                fields[0].isVarint(1) &&
                fields[1].isVarint(MAGIC) &&
                fields[2].number == sub
        val raw = if (shaped) fields?.get(2)?.bytes else null
        val inner = raw?.let(ProtoFields::read)
        return raw != null && inner != null && innerFits(command, raw, inner)
    }

    private fun innerFits(
        command: Int,
        raw: ByteArray,
        inner: List<ProtoField>,
    ): Boolean =
        when (command) {
            CTRL, VAD_INFO, PROMPT -> oneByte(raw, oneByteValues.getValue(command))
            HEARTBEAT -> inner.size == 1 && inner[0].isVarint(1) && inner[0].value in 0L..Int.MAX_VALUE.toLong()
            ANALYSE -> inner.isEmpty()
            else -> textFits(command, inner)
        }

    /** Exactly `08 v` with v in [values]: one field 1, one byte, nothing else. */
    private fun oneByte(
        raw: ByteArray,
        values: Set<Int>,
    ): Boolean = raw.size == 2 && raw[0].toInt() == VALUE_TAG && raw[1].toInt() in values

    private fun textFits(
        command: Int,
        inner: List<ProtoField>,
    ): Boolean {
        val numbers = inner.map { it.number }
        val flags = inner.filter { it.number != TEXT }
        val ending = command == REPLY && flags.any { it.isVarint(TEXT_END) && it.value == 1L }
        return numbers.size == numbers.toSet().size &&
            inner.count { it.number == TEXT && isText(it.bytes, if (ending) 0 else 1) } == 1 &&
            flags.all(::flagFits)
    }

    /** cmdCnt only as 0; streamEnable and fTextEnd as 0 or 1. */
    private fun flagFits(flag: ProtoField): Boolean =
        (flag.isVarint(CMD_CNT) && flag.value == 0L) ||
            ((flag.isVarint(TEXT_END) || flag.isVarint(STREAM_ENABLE)) && flag.value in 0L..1L)

    private fun isText(
        bytes: ByteArray?,
        least: Int,
    ): Boolean =
        bytes != null &&
            bytes.size in least..MAX_TEXT_BYTES &&
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                true
            } catch (_: CharacterCodingException) {
                false
            }
}
