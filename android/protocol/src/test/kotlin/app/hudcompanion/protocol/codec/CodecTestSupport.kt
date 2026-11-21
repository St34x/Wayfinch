// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.fixtureDir
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf

internal const val FRAME_ID = "01JABCDEFGHJKMNPQRSTVWXYZ0"
internal const val FRAME_TS = "2026-10-03T18:00:00Z"

/** The text of `protocol/fixtures/<dir>/<file>`; [file] is the `file` of the index entry (with its extension). */
internal fun fixtureText(
    dir: String,
    file: String,
): String = fixtureDir.resolve(dir).resolve(file).readText()

/** A frame as one line of JSON; [extra] is more top-level members (`,"seq":7`), [body] the body object. */
internal fun frameText(
    type: String,
    body: String,
    extra: String = "",
): String = """{"v":1,"id":"$FRAME_ID","type":"$type","ts":"$FRAME_TS"$extra,"body":$body}"""

/** [text] as a JSON string literal (non-ASCII characters stay as they are). */
internal fun quoted(text: String): String = JsonPrimitive(text).toString()

internal fun msgInText(text: String): String = frameText("msg.in", """{"text":${quoted(text)},"origin":"ptt"}""")

/** [frame] followed by spaces up to exactly [bytes] UTF-8 bytes (trailing white space is valid JSON). */
internal fun paddedTo(
    frame: String,
    bytes: Int,
): String {
    val size = frame.encodeToByteArray().size
    check(size <= bytes) { "frame is already $size bytes" }
    return frame + " ".repeat(bytes - size)
}

/** The directions an index entry's `dir` names: `d2s`, `s2d` or `both`. */
internal fun directionsOf(dir: String): List<Direction> =
    when (dir) {
        "d2s" -> listOf(Direction.D2S)
        "s2d" -> listOf(Direction.S2D)
        else -> Direction.entries
    }

/** The directions the frame in [text] may travel (its type's row), or both when the type is unknown. */
internal fun directionsOfFrame(text: String): List<Direction> {
    val type = (Json.parseToJsonElement(text).jsonObject["type"] as? JsonPrimitive)?.content
    return typeDirections[type]?.toList() ?: Direction.entries
}

internal fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

internal fun JsonElement.entry(key: String): String? = (this as? JsonObject)?.get(key)?.jsonPrimitive?.content

/** The refusal in [result]; fails the test when the frame was accepted. */
internal fun refusalOf(result: CodecResult<*>): CodecResult.Refused =
    assertInstanceOf(CodecResult.Refused::class.java, result, "the frame was accepted")

internal fun assertRefused(
    code: RefusalCode,
    path: String,
    result: CodecResult<*>,
) {
    val refusal = refusalOf(result)
    assertEquals(code to path, refusal.code to refusal.path)
}

/** Counts the calls of the two readers that `inspect` takes. */
internal class CountingReaders {
    var parsed = 0
    var decoded = 0

    fun read(
        text: String,
        direction: Direction,
    ): CodecResult<Envelope> =
        inspect(
            text,
            direction,
            parse = {
                parsed++
                Json.parseToJsonElement(it)
            },
            decode = {
                decoded++
                decodeEnvelope(it)
            },
        )
}
