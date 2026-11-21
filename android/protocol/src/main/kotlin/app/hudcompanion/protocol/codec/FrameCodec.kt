// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.decodeEnvelope
import app.hudcompanion.protocol.generated.encodeEnvelope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val NOT_JSON = "the frame is not valid JSON"

/**
 * Reads a server-to-device frame: every rule of `protocol/README.md` (frame caps before any parse, nesting, syntax,
 * the generated strict decoder, surrogates, `seq` direction, depth of the open fields, UTF-8 byte limits, Feb 29), or
 * the rule that refused it. Never throws; the refusal names a field, never the text.
 */
public fun decodeIncoming(text: String): CodecResult<Envelope> = inspect(text, Direction.S2D)

/** The JSON text of a device-to-server [frame], or the rule it breaks: an invalid frame is never returned as text. */
public fun encodeOutgoing(frame: Envelope): CodecResult<String> =
    encodeText(frame).andThen { text -> inspect(text, Direction.D2S).andThen { CodecResult.Ok(text) } }

private fun encodeText(frame: Envelope): CodecResult<String> =
    deepOpenField(frame.body)?.let { refused(RefusalCode.FRAME_TOO_DEEP, it) }
        ?: try {
            CodecResult.Ok(encodeEnvelope(frame))
        } catch (_: IllegalArgumentException) {
            // SerializationException is one
            refused(RefusalCode.INVALID_FRAME, "frame")
        }

/** Runs every rule on [text] for a frame going [direction]; [parse] and [decode] are the two readers a test counts. */
internal fun inspect(
    text: String,
    direction: Direction,
    parse: (String) -> JsonElement = { Json.parseToJsonElement(it) },
    decode: (String) -> Envelope = ::decodeEnvelope,
): CodecResult<Envelope> {
    // a UTF-16 unit is at least one byte: a longer text is over the cap without being encoded
    val size = if (text.length > FRAME_CAP) FRAME_CAP + 1 else text.encodeToByteArray().size
    return refuseBeforeParsing(text, size)
        ?: readTree(text, size, parse).andThen { tree ->
            decodeFrame(text, decode).andThen { envelope ->
                val frame = ReadFrame(tree as JsonObject, envelope, direction) // decoded: so an object
                refuseByRules(frame) ?: CodecResult.Ok(envelope)
            }
        }
}

/** The frame caps, counted on the UTF-8 bytes ([size]) before any parser runs, and the raw nesting pre-scan. */
private fun refuseBeforeParsing(
    text: String,
    size: Int,
): CodecResult.Refused? {
    if (size > FRAME_CAP) return refused(RefusalCode.FRAME_TOO_LARGE, "frame")
    val scan = scanRaw(text)
    return when {
        scan.tooDeep -> refused(RefusalCode.FRAME_TOO_DEEP, "frame")
        size > capFor(scan.topLevelTypes) -> refused(RefusalCode.FRAME_TOO_LARGE, "frame")
        else -> null
    }
}

/** The syntax pass, then the cap of the parsed `type` (an escaped spelling escapes the raw scan) and the text rule. */
private fun readTree(
    text: String,
    size: Int,
    parse: (String) -> JsonElement,
): CodecResult<JsonElement> {
    val tree =
        try {
            parse(text)
        } catch (_: IllegalArgumentException) {
            // SerializationException is one
            return refused(RefusalCode.INVALID_JSON, "frame")
        }
    val type = ((tree as? JsonObject)?.get("type") as? JsonPrimitive)?.content
    return when {
        size > capFor(setOfNotNull(type)) -> refused(RefusalCode.FRAME_TOO_LARGE, "frame")
        hasLoneSurrogate(tree) -> refused(RefusalCode.INVALID_TEXT, "frame")
        else -> CodecResult.Ok(tree)
    }
}

private fun decodeFrame(
    text: String,
    decode: (String) -> Envelope,
): CodecResult<Envelope> =
    try {
        CodecResult.Ok(decode(text))
    } catch (e: IllegalArgumentException) {
        // the generated decoder's refusals are SerializationExceptions
        val code = if (e.message.orEmpty().startsWith(NOT_JSON)) RefusalCode.INVALID_JSON else RefusalCode.INVALID_FRAME
        refused(code, "frame")
    }
