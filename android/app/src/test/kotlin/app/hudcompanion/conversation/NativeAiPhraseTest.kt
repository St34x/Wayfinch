// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Real-phrase rule (operator 2026-11-18): a final token, or N words, or N letters/digits (defaults 2, 2); 0 = off. */
class NativeAiPhraseTest {
    private val rule = NativeAiPhrase(minWords = 2, minChars = 3)

    @Test
    fun `one short token of noise is no phrase, two words or three letters are`() {
        listOf("a", "м", "o.", "да", " ", "", "...").forEach { assertFalse(rule.enough(it), it) }
        listOf("нет", "yes", "и я", "a b", "42 1", "который час").forEach { assertTrue(rule.enough(it), it) }
    }

    @Test
    fun `a final token makes any non-blank text a phrase that extends the wait`() {
        assertTrue(rule.extends("да", settled = "да"))
        assertFalse(rule.extends("да", settled = ""))
        assertFalse(rule.extends("a", settled = ","), "punctuation alone is not a final word")
        assertFalse(rule.extends(" ", settled = "да"))
    }

    @Test
    fun `counts are words with a letter or digit and the letters and digits, never more`() {
        assertEquals(2 to 5, rule.counts("ok, ещё"))
        assertEquals(0 to 0, rule.counts(" - , "))
    }

    @Test
    fun `with the default minimums a two-letter answer is a phrase and one letter is not`() {
        val byDefault = NativeAiTiming().let { NativeAiPhrase(it.phraseMinWords, it.phraseMinChars) }
        listOf("да", "ok", "no", "42").forEach { assertTrue(byDefault.enough(it), it) }
        listOf("a", "м", "o.", " ").forEach { assertFalse(byDefault.enough(it), it) }
    }

    @Test
    fun `a minimum of 0 turns the rule off for any non-blank text`() {
        assertTrue(NativeAiPhrase(0, 3).enough("a"))
        assertTrue(NativeAiPhrase(2, 0).enough("м"))
        assertFalse(NativeAiPhrase(0, 0).enough(" "))
    }
}
