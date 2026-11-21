// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.fixtureNames
import app.hudcompanion.protocol.generated.decodeEnvelope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

private const val CASES_PER_FIXTURE = 300
private const val FUZZ_SEED = 18
private val palette =
    "\" \\ { } [ ] : , 0 9 e - . null true 1e999".split(' ') +
        "\ud800|\udc00|\\ud800|\\u0000|\u00e9|\ud83d\ude00| |\n|\u2028|\\\"|\\u|\ufeff|\u202e".split('|')

/** A frame text of every fixture directory that holds frames. */
private fun frameTexts(): List<String> =
    listOf("valid", "codec-valid", "invalid", "codec-invalid", "raw-invalid").flatMap { dir ->
        fixtureNames(dir).map { fixtureText(dir, "$it.json") }
    }

private fun replaceFirstWordChar(
    text: String,
    piece: String,
): String {
    val found = Regex("[0-9a-z]").find(text) ?: return text
    return text.replaceRange(found.range, piece)
}

private fun mutate(
    text: String,
    random: Random,
): String {
    val at = random.nextInt(text.length + 1)
    val piece = palette.random(random)
    val head = text.substring(0, at)
    val tail = text.substring(at)
    return when (random.nextInt(6)) {
        0 -> head + piece + tail
        1 -> head + tail.drop(random.nextInt(1, 8))
        2 -> head
        3 -> head + tail.take(random.nextInt(1, 40)) + tail
        4 -> head + piece.repeat(random.nextInt(1, 200)) + tail
        else -> replaceFirstWordChar(text, piece)
    }
}

private fun prefixes(text: String): List<String> {
    val cuts = generateSequence(0) { if (it < text.length) text.offsetByCodePoints(it, 1) else null }
    return cuts.takeWhile { it < text.length }.map { text.substring(0, it) }.toList()
}

/** The prefixes of [text] that [verdictOf] does not call invalid JSON, in either direction. */
private fun badPrefixes(
    label: String,
    text: String,
): List<String> {
    val verdicts = prefixes(text).flatMap { prefix -> Direction.entries.map { it to verdictOf(prefix, it) } }
    val bad = verdicts.filter { (_, verdict) -> verdict != RefusalCode.INVALID_JSON.wire }
    return bad.map { (direction, verdict) -> "$label $direction -> $verdict" }
}

/** No input makes the codec throw: awkward texts, every prefix of a valid frame and seeded mutations of fixtures. */
class CodecNoThrowTest {
    @Test
    fun `every proper prefix of a valid frame is refused as invalid JSON and none throws`() {
        val bad =
            listOf("valid", "codec-valid").flatMap { dir ->
                fixtureNames(dir).flatMap { name -> badPrefixes("$dir/$name", fixtureText(dir, "$name.json").trim()) }
            }
        assertTrue(bad.isEmpty(), "${bad.size} prefixes:\n" + bad.take(40).joinToString("\n"))
    }

    @Test
    fun `seeded mutations of every fixture never throw in either direction`() {
        val random = Random(FUZZ_SEED)
        val thrown = mutableListOf<String>()
        var accepted = 0
        for (text in frameTexts()) {
            repeat(CASES_PER_FIXTURE) {
                var mutant = text
                repeat(random.nextInt(1, 4)) { mutant = mutate(mutant, random) }
                for (direction in Direction.entries) {
                    val verdict = verdictOf(mutant, direction)
                    if (verdict.startsWith("THROWN")) thrown += "$direction $verdict size=${mutant.length}"
                    if (verdict == "ok") accepted++
                }
            }
        }
        println("FUZZ accepted=$accepted thrown=${thrown.size}")
        assertTrue(thrown.isEmpty(), "thrown:\n" + thrown.take(20).joinToString("\n"))
    }

    @Test
    fun `an awkward text is refused by the rule of its kind and never throws`() {
        val awkward =
            mapOf(
                "" to RefusalCode.INVALID_JSON,
                "\ufeff{}" to RefusalCode.INVALID_JSON,
                "\u0000" to RefusalCode.INVALID_JSON,
                "{}" to RefusalCode.INVALID_FRAME,
                "[]" to RefusalCode.INVALID_FRAME,
                "null" to RefusalCode.INVALID_FRAME,
                "\ud800" to RefusalCode.INVALID_JSON,
                "\"" + "\\".repeat(65_535) to RefusalCode.INVALID_JSON,
                "{\"a\":\"" + "\\u".repeat(30_000) to RefusalCode.INVALID_JSON,
                "[".repeat(65_536) to RefusalCode.FRAME_TOO_DEEP,
                "[".repeat(65_537) to RefusalCode.FRAME_TOO_LARGE,
                "\"".repeat(65_536) to RefusalCode.INVALID_JSON,
                "{\"type\":\"audio.chunk\"" + " ".repeat(40_000) to RefusalCode.FRAME_TOO_LARGE,
                // unterminated: the type is not read from the raw text
                "{\"type\":\"audio.chunk" + "x".repeat(40_000) to RefusalCode.INVALID_JSON,
                "\ud83d\ude00".repeat(16_385) to RefusalCode.FRAME_TOO_LARGE,
            )
        for ((text, code) in awkward) {
            for (direction in Direction.entries) {
                assertEquals(code.wire, verdictOf(text, direction), "${text.take(30)}... (${text.length}) $direction")
            }
        }
    }

    @Test
    fun `encoding a decoded fixture never throws and refuses a frame the device may not send`() {
        for (name in fixtureNames("valid") + fixtureNames("codec-valid")) {
            val dir = if (name in fixtureNames("valid")) "valid" else "codec-valid"
            val frame = decodeEnvelope(fixtureText(dir, "$name.json"))
            val result = encodeOutgoing(frame)
            val type = frame.body.frameType
            val mayLeave = Direction.D2S in typeDirections.getValue(type) && frame.seq == null
            assertEquals(mayLeave, result is CodecResult.Ok, "$dir/$name -> $result")
        }
    }

    @Test
    fun `encoding a frame with an oversized or unpaired-surrogate text is refused and never throws`() {
        val big = decodeEnvelope(msgInText("a".repeat(2_048)))
        assertTrue(encodeOutgoing(big) is CodecResult.Ok)
        for (text in listOf("a".repeat(2_049), "a".repeat(70_000), "\ud83d\ude00".repeat(513))) {
            val frame = runCatching { decodeEnvelope(msgInText(text)) }.getOrNull() ?: continue
            assertTrue(encodeOutgoing(frame) is CodecResult.Refused, "text of ${text.length} units")
        }
        val lone = runCatching { decodeEnvelope(msgInText("a\ud800b")) }.getOrNull()
        if (lone != null) assertTrue(encodeOutgoing(lone) is CodecResult.Refused, "a lone surrogate was sent")
    }
}
