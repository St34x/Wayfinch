// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/**
 * The real-phrase rule of the native AI window (operator decision 2026-11-18 (b)): noise the speech provider turns into
 * one short token (`a`, `м`) must neither keep a follow-up wait open nor be asked. New words of a turn [extends] a wait
 * (and start his words: live ASK, re-arm ENTER) only when they hold a final token or are [enough]: at least [minWords]
 * words or at least [minChars] letters/digits, counted after the filler filter (the words come filtered). A capture
 * that ends below both minimums is dropped by the turn, never asked. A minimum of 0 turns the rule off. Counts only, no
 * word is kept or logged here.
 */
internal class NativeAiPhrase(
    private val minWords: Int,
    private val minChars: Int,
) {
    /** True when [text], his new words, may start or extend a wait: a final token in [settled], or [enough]. */
    fun extends(
        text: String,
        settled: String,
    ): Boolean = text.isNotBlank() && (settled.any(Char::isLetterOrDigit) || enough(text))

    /** True when [text] is long enough to be asked: [minWords] words or [minChars] letters/digits. */
    fun enough(text: String): Boolean {
        if (text.isBlank()) return false
        val (words, chars) = counts(text)
        return words >= minWords || chars >= minChars
    }

    /** The words (runs with a letter or digit) and the letters/digits of [text]: counts for a log line. */
    fun counts(text: String): Pair<Int, Int> {
        val words = text.split(' ', '\t', '\n').count { word -> word.any(Char::isLetterOrDigit) }
        return words to text.count(Char::isLetterOrDigit)
    }
}
