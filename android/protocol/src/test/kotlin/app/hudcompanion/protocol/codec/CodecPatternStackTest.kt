// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val SMALL_STACK_KB = 256L
private const val SEGMENTS = 30_000

/** A frame whose patterned field is `n` characters or segments long; [sizes] are the `n` whose frame fits the cap. */
private class LongField(
    val label: String,
    val sizes: List<Int>,
    val build: (Int) -> String,
)

private fun skillName(segments: Int): String = "a${".b".repeat(segments)}"

private fun langTag(segments: Int): String = "en${"-ab".repeat(segments)}"

private val longSkillName =
    LongField("skill.call.skill a+.b*n", listOf(6_000, SEGMENTS)) { n ->
        val body = """{"callId":"c1","skill":"${skillName(n)}","args":{},"mode":"act","deadlineMs":10000}"""
        frameText("skill.call", body, ",\"seq\":3")
    }
private val longLangHint =
    LongField("msg.in.langHint en+-ab*n", listOf(6_000, 20_000)) { n ->
        frameText("msg.in", """{"text":"hi","origin":"ptt","langHint":"${langTag(n)}"}""")
    }
private val longLangHints =
    LongField("meeting.start.langHints[] en+-ab*n", listOf(6_000, 20_000)) { n ->
        val body = """{"meetingId":"$FRAME_ID","langHints":["${langTag(n)}"],"hintLevel":"medium","mic":"glasses"}"""
        frameText("meeting.start", body)
    }
private val fields = listOf(longSkillName, longLangHint, longLangHints)

private fun verdict(
    field: LongField,
    n: Int,
    kb: Long,
    direction: Direction = Direction.S2D,
): String = field.build(n).let { text -> onStack(kb) { verdictOf(text, direction) } }

/** Every text over [alphabet] of at most [length] characters, the empty one included. */
private fun allTexts(
    alphabet: String,
    length: Int,
): List<String> {
    var layer = listOf("")
    val all = mutableListOf("")
    repeat(length) {
        layer = layer.flatMap { prefix -> alphabet.map { prefix + it } }
        all += layer
    }
    return all
}

/**
 * A long `langTag` or `skillName` is refused by its schema `maxLength` before any regex runs, and the two patterns
 * that end in a repeated group are matched by splitting, so no input makes the matcher recurse: `java.util.regex`
 * recurses once per iteration of such a group and a hostile server could end the reading thread with a stack overflow.
 */
class CodecPatternStackTest {
    @Test
    fun `a field of up to 100 segments never overflows even a 512 KiB stack`() {
        for (field in fields) {
            for (direction in Direction.entries) {
                assertTrue(!verdict(field, 100, 512, direction).startsWith("THROWN"), "${field.label} $direction")
            }
        }
    }

    @Test
    fun `a long skill name or language tag is refused as an invalid frame on a small stack in both directions`() {
        // the size of the review (a 60 KB skill name) and the sizes that overflowed the stack of the unbounded regexes
        for (field in fields) {
            for (n in field.sizes) {
                for (direction in Direction.entries) {
                    assertEquals("invalid_frame", verdict(field, n, SMALL_STACK_KB, direction), "${field.label} $n")
                }
            }
        }
    }

    @Test
    fun `the split matchers take a 60 KB text on a small stack where the regex of the schema would not`() {
        val long = mapOf("skillName" to skillName(SEGMENTS), "langTag" to langTag(SEGMENTS))
        for ((name, text) in long) {
            val pattern = patterns.getValue(name)
            assertTrue(onStack(SMALL_STACK_KB) { pattern.matchesShape(text) }, name)
            assertFalse(onStack(SMALL_STACK_KB) { pattern.accepts(text) }, "$name: over its maxLength")
        }
    }

    @Test
    fun `a text over the maxLength of a pattern is refused whatever its length`() {
        val long = "a".repeat(10_000_000)
        for ((name, pattern) in patterns) {
            assertFalse(onStack(SMALL_STACK_KB) { pattern.accepts(long) }, name)
        }
        val opaque = patterns.getValue("opaqueId")
        assertTrue(opaque.accepts("a".repeat(opaque.maxChars)) && !opaque.accepts("a".repeat(opaque.maxChars + 1)))
    }

    @Test
    fun `the split matchers accept exactly the language of the schema regexes on every short text`() {
        for (name in listOf("langTag", "skillName")) {
            val pattern = patterns.getValue(name)
            for (alphabet in listOf("aA1-._" to 6, "a-." to 11)) {
                for (text in allTexts(alphabet.first, alphabet.second)) {
                    assertEquals(pattern.matchesSchemaRegex(text), pattern.matchesShape(text), "$name: '$text'")
                }
            }
        }
    }

    @Test
    fun `a legitimate frame at the limit of base64 chunk length passes on a small stack`() {
        val chunk = "A".repeat(31_744)
        val text = frameText("audio.chunk", """{"clipId":"c1","chunk":"$chunk"}""")
        assertTrue(text.length < AUDIO_FRAME_CAP)
        assertEquals("ok", onStack(512) { verdictOf(text, Direction.D2S) })
    }
}
