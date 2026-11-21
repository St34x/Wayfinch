// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.protocol.json.StrictJson
import app.hudcompanion.protocol.json.StrictJsonResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException

/**
 * The notification rows of the gate: the notification service `0x04` and the file services `0xC4` (commands) and
 * `0xC5` (data), decided here alone. Only these frames pass, everything else on the three services is denied:
 * - `0x04` cmd 1 CTRL: the top level exactly `{1: 1, 2: magic, 3: sub}` in this order; the sub-message holds the
 *   fields 1 enable (0 or 1), 2 auto display (0 or 1), 3 display time (3, 5 or 10, the values of
 *   `notifications.display_time_s`; never the live setting) and 5 do not disturb (0 or 1), each once, varints only;
 * - `0x04` cmd 3 WHITELIST_CTRL exactly `{1: 3, 2: magic, 6: {1: 1}}` (the firmware's app whitelist off);
 * - `0xC4` START (cid 0): exactly 93 bytes, `00`, file type u32 LE 1, length u32 LE 1..4096, any CRC32, then the 80
 *   bytes `user/notify_whitelist.json` padded with 0x00; DATA (cid 1) exactly `01`; RESULT_CHECK (cid 2) exactly `02`;
 * - `0xC5` the notification file: strict UTF-8, `{` first and `}` last, one object `{"android_notification": {...}}`
 *   (read by [StrictJson]: no duplicate key after unescaping, no BOM, no trailing text) whose body holds exactly the
 *   9 keys `msg_id` (integer 1..2^30-1), `action` (integer 0), `time_s` (integer), `date` (`yyyyMMddTHHmmss`),
 *   `app_identifier` (an Android package name), `title`, `subtitle`, `message`, `display_name` (strings); an integer
 *   has no sign, fraction or exponent; a string holds no U+0000 and no unpaired surrogate (it has no UTF-8 form), and
 *   stays within its firmware byte cap, measured on the decoded UTF-8 bytes: `title`, `subtitle`, `app_identifier`
 *   63, `message` 511, `display_name` 31.
 * The gate keeps no state and reads no settings: it cannot tie a `0xC5` file to its START, but `0xC5` passes only in
 * this shape and START only with type 1 and this path, so no other file can be written. For every other service
 * [admits] is true.
 */
internal object NotifyRow {
    private const val NOTIFICATION = 0x04
    private const val FILE_COMMAND = 0xC4
    private const val FILE_DATA = 0xC5
    private const val CTRL = 1L
    private const val WHITELIST_CTRL = 3L
    private const val MAGIC = 2
    private const val TOP_FIELDS = 3
    private const val CTRL_BODY = 3
    private const val WHITELIST_BODY = 6
    private const val ENABLE = 1
    private const val AUTO_DISPLAY = 2
    private const val DISPLAY_TIME = 3
    private const val DND = 5
    private const val CID_START = 0
    private const val CID_DATA = 1
    private const val CID_RESULT_CHECK = 2
    private const val START_SIZE = 93
    private const val WORDS_OFFSET = 1
    private const val WORDS_SIZE = 8
    private const val PATH_OFFSET = 13
    private const val PATH_FIELD = 80
    private const val NOTIFICATION_FILE = 1L
    private const val U32_MASK = 0xFFFFFFFFL
    private const val PATH = "user/notify_whitelist.json"

    private val switch = setOf(0L, 1L)

    @Suppress("MagicNumber") // the data of the row: the three display times of the setting, in seconds
    private val displayTimes = setOf(3L, 5L, 10L)

    /** CTRL sub-message field -> its allowed values: each of the four once, nothing else. */
    private val ctrlValues =
        mapOf(ENABLE to switch, AUTO_DISPLAY to switch, DISPLAY_TIME to displayTimes, DND to switch)
    private val pathField = PATH.toByteArray(Charsets.US_ASCII).copyOf(PATH_FIELD)

    /** The services this row decides alone. */
    val SERVICES: Set<Int> = setOf(NOTIFICATION, FILE_COMMAND, FILE_DATA)

    /** True unless [serviceId] is one of [SERVICES] and [payload] is not one of the frames described above. */
    fun admits(
        serviceId: Int,
        command: Int,
        payload: ByteArray,
    ): Boolean =
        when (serviceId) {
            NOTIFICATION -> command.toLong() in setOf(CTRL, WHITELIST_CTRL) && isControl(payload)
            FILE_COMMAND -> isFileCommand(payload)
            FILE_DATA -> isNotificationFile(payload)
            else -> true
        }

    /** `{1: cmd, 2: magic, <body>}` with the body of CTRL or WHITELIST_CTRL, nothing else. */
    private fun isControl(payload: ByteArray): Boolean {
        val top =
            ProtoFields
                .read(payload)
                ?.takeIf { it.size == TOP_FIELDS && it[0].isVarint(1) && it[1].isVarint(MAGIC) }
        val inner = top?.get(2)?.bytes?.let(ProtoFields::read)
        return top != null && inner != null && bodyFits(top[0].value, top[2].number, inner)
    }

    private fun bodyFits(
        command: Long,
        field: Int,
        inner: List<ProtoField>,
    ): Boolean =
        when (command) {
            CTRL -> field == CTRL_BODY && isCtrl(inner)
            WHITELIST_CTRL -> field == WHITELIST_BODY && isWhitelistOff(inner)
            else -> false
        }

    /** Fields 1, 2, 3 and 5, each once, each a varint of its allowed values. */
    private fun isCtrl(inner: List<ProtoField>): Boolean {
        val numbers = inner.map { it.number }
        val once = numbers.size == ctrlValues.size && numbers.toSet() == ctrlValues.keys
        return once && inner.all { it.bytes == null && it.value in ctrlValues.getValue(it.number) }
    }

    /** Exactly `{1: 1}`: whitelist disable 1. */
    private fun isWhitelistOff(inner: List<ProtoField>): Boolean =
        inner.size == 1 && inner[0].isVarint(1) && inner[0].value == 1L

    private fun isFileCommand(payload: ByteArray): Boolean =
        when (payload.size) {
            START_SIZE -> isStart(payload)
            1 -> payload[0].toInt() == CID_DATA || payload[0].toInt() == CID_RESULT_CHECK
            else -> false
        }

    private fun isStart(payload: ByteArray): Boolean {
        val words = ByteBuffer.wrap(payload, WORDS_OFFSET, WORDS_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val type = words.int.toLong() and U32_MASK
        val length = words.int.toLong() and U32_MASK
        val path = payload.copyOfRange(PATH_OFFSET, START_SIZE)
        return payload[0].toInt() == CID_START &&
            type == NOTIFICATION_FILE &&
            length in 1L..MAX_FILE.toLong() &&
            path.contentEquals(pathField)
    }
}

private const val MAX_FILE = 4096 // the longest file a START may announce
private const val ROOT = "android_notification"
private const val DEPTH = 2 // the file object and its one body object; the file size is bounded by its START
private const val OPEN: Byte = 0x7B // '{'
private const val CLOSE: Byte = 0x7D // '}'
private const val MSG_ID_MAX = (1L shl 30) - 1
private const val NAME_CAP = 63
private const val MESSAGE_CAP = 511
private const val DISPLAY_NAME_CAP = 31
private val digits = Regex("0|[1-9][0-9]*")
private val date = Regex("[0-9]{8}T[0-9]{6}")
private val androidPackage = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

/** Body key -> its check: the 9 keys of the notification file and nothing else. */
private val bodyRules: Map<String, (JsonElement) -> Boolean> =
    mapOf(
        "msg_id" to { value -> integer(value)?.let { it in 1L..MSG_ID_MAX } == true },
        "action" to { value -> integer(value) == 0L },
        "time_s" to { value -> integer(value) != null },
        "date" to { value -> text(value, Int.MAX_VALUE)?.let(date::matches) == true },
        "app_identifier" to { value -> text(value, NAME_CAP)?.let(androidPackage::matches) == true },
        "title" to { value -> text(value, NAME_CAP) != null },
        "subtitle" to { value -> text(value, NAME_CAP) != null },
        "message" to { value -> text(value, MESSAGE_CAP) != null },
        "display_name" to { value -> text(value, DISPLAY_NAME_CAP) != null },
    )

private fun isNotificationFile(payload: ByteArray): Boolean {
    val framed = payload.size > 1 && payload.first() == OPEN && payload.last() == CLOSE
    val json = if (framed) strictUtf8(payload)?.takeIf(::unsigned) else null
    val read = json?.let { StrictJson.readObject(it, Int.MAX_VALUE, DEPTH) } as? StrictJsonResult.Read
    val body = read?.value?.takeIf { it.size == 1 }?.get(ROOT) as? JsonObject
    return body != null && body.keys == bodyRules.keys && body.all { (key, value) -> bodyRules.getValue(key)(value) }
}

/** No `-` outside a string: the reader reads `-0` as the integer 0, so a sign is refused on the text itself. */
private fun unsigned(json: String): Boolean {
    var inString = false
    var escaped = false
    var minus = false
    for (char in json) {
        when {
            escaped -> escaped = false
            inString && char == '\\' -> escaped = true
            char == '"' -> inString = !inString
            !inString && char == '-' -> minus = true
        }
    }
    return !minus
}

private fun strictUtf8(bytes: ByteArray): String? =
    try {
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

/** A JSON integer without sign, fraction or exponent, else null. */
private fun integer(value: JsonElement): Long? =
    (value as? JsonPrimitive)
        ?.takeIf { !it.isString && digits.matches(it.content) }
        ?.content
        ?.toLongOrNull()

/** A JSON string of at most [cap] UTF-8 bytes with no U+0000 and no unpaired surrogate, else null. */
private fun text(
    value: JsonElement,
    cap: Int,
): String? =
    (value as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.takeIf { '\u0000' !in it && pairedSurrogates(it) && it.toByteArray(Charsets.UTF_8).size <= cap }

private fun pairedSurrogates(text: String): Boolean {
    var index = 0
    var paired = true
    while (paired && index < text.length) {
        val char = text[index]
        val pair = char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()
        paired = pair || !char.isSurrogate()
        index += if (pair) 2 else 1
    }
    return paired
}
