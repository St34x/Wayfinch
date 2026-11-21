// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.decodeEnvelope
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val STACK_KB = 256L
private const val HUGE = 59_000
private const val FRAME_ROOM = 1_000

/** Texts of about [size] characters in the shapes that make a backtracking matcher recurse or crawl. */
private fun hostileTexts(size: Int): List<String> =
    listOf(
        "a" + ".b".repeat(size / 2),
        "en" + "-ab".repeat(size / 3),
        "A".repeat(size),
        "0-".repeat(size / 2),
        "a_".repeat(size / 2),
        "A+/=".repeat(size / 4),
    )

private val patternFieldRows =
    patternFields.flatMap { (name, fields) -> fields.split(' ').map { name to it } }

private fun frameOf(
    field: String,
    value: String,
): String = requireNotNull(frameWithField(field, JsonPrimitive(value))) { "no fixture carries $field" }.toString()

/**
 * Hostile text from the wire in every field that has a pattern: the codec answers with a refusal and never lets the
 * matcher (or anything else) end the reading thread, whatever the field and whichever way the frame travels.
 */
class CodecHostileInputTest {
    @Test
    fun `a 59 KB value in any patterned field is an invalid frame on a 256 KiB stack, whichever way the frame goes`() {
        for ((_, field) in patternFieldRows) {
            val owner = field.substringBefore(':')
            val size = minOf(HUGE, capFor(setOf(owner)) - FRAME_ROOM)
            for (value in hostileTexts(size)) {
                val text = frameOf(field, value)
                for (direction in directionsOfFrame(text)) {
                    val verdict = onStack(STACK_KB) { verdictOf(text, direction) }
                    assertEquals("invalid_frame", verdict, "$field $direction ${value.take(8)}")
                }
            }
        }
    }

    @Test
    fun `a long skill name reaches neither decodeIncoming nor the encoder as an exception`() {
        val skill = frameOf("skill.call:skill", "a" + ".b".repeat(30_000))
        assertRefused(RefusalCode.INVALID_FRAME, "body.skill", onStack(STACK_KB) { decodeIncoming(skill) })
        val hint = frameOf("msg.in:langHint", "en" + "-ab".repeat(20_000))
        assertRefused(RefusalCode.INVALID_FRAME, "body.langHint", onStack(STACK_KB) { decodeIncoming(hint) })
        val encoded = onStack(STACK_KB) { encodeOutgoing(decodeEnvelope(hint)) }
        assertRefused(RefusalCode.INVALID_FRAME, "body.langHint", encoded)
    }

    @Test
    fun `no pattern accepts a 60 KB text and none of them recurses on it`() {
        for ((name, pattern) in patterns) {
            for (text in hostileTexts(60_000)) {
                assertFalse(onStack(STACK_KB) { pattern.accepts(text) }, "$name accepts ${text.take(8)}")
                onStack(STACK_KB) { pattern.matchesShape(text) } // the pattern alone must not overflow either
            }
        }
    }

    @Test
    fun `an audio chunk of the longest length is judged by its padding on a 256 KiB stack`() {
        val body = "A".repeat(31_740)
        val verdicts =
            mapOf(
                "AAAA" to "ok",
                "AAA=" to "ok",
                "AA==" to "ok",
                "A===" to "invalid_frame",
                "AAAAA" to "invalid_frame",
                "!AAA" to "invalid_frame",
                "AA=A" to "invalid_frame",
            )
        for ((tail, expected) in verdicts) {
            val text = frameOf("audio.chunk:chunk", body + tail)
            assertTrue(text.length < AUDIO_FRAME_CAP, "frame fits the audio cap")
            assertEquals(expected, onStack(STACK_KB) { verdictOf(text, Direction.D2S) }, "tail $tail")
        }
    }
}
