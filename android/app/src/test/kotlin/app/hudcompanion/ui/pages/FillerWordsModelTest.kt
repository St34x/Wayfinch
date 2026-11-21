// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * What an add and a one-tap remove make of the ONE word list of a language (v4 of I-15b, operator 2026-11-20 ~11:00:
 * no built-in / own split; was two lists, a built-in and his own, in I-15).
 */
class FillerWordsModelTest {
    private val seeded = listOf("э-э", "эм", "мм @unit")

    @Test
    fun `a typed word is trimmed, lower cased and appended at the end of the list`() {
        val first = FillerWordsModel.add(seeded, "  Ну ")
        assertNull(first.problem)
        assertEquals(seeded + "ну", first.words)
        val second = FillerWordsModel.add(first.words, "Как   Бы")
        assertNull(second.problem)
        assertEquals(seeded + listOf("ну", "как бы"), second.words)
    }

    @Test
    fun `an empty input stores nothing and says so`() {
        listOf("", "   ").forEach {
            val r = FillerWordsModel.add(seeded, it)
            assertEquals(WordProblem.EMPTY, r.problem)
            assertEquals(seeded, r.words)
        }
    }

    @Test
    fun `an input that is no word stores nothing and says so`() {
        listOf("a,b", "ну!", "x/y", "#ну", "a\\b", "мм @unit").forEach {
            val r = FillerWordsModel.add(seeded, it)
            assertEquals(WordProblem.INVALID, r.problem, it)
            assertEquals(seeded, r.words, it)
        }
    }

    @Test
    fun `a word already in the list stores nothing, in any case, a seeded word compared without its mark`() {
        listOf("Э-Э", "эм", " Мм ").forEach {
            assertEquals(WordProblem.KNOWN, FillerWordsModel.add(seeded, it).problem, it)
        }
    }

    @Test
    fun `a list has no size limit of ours`() {
        var words = emptyList<String>()
        repeat(500) { words = FillerWordsModel.add(words, "слово$it").also { r -> assertNull(r.problem) }.words }
        assertEquals(500, words.size)
    }

    @Test
    fun `a remove takes that word out at once, a seeded one too, and leaves the order of the rest`() {
        assertEquals(listOf("a", "c"), FillerWordsModel.remove(listOf("a", "b", "c"), "b"))
        assertEquals(listOf("a"), FillerWordsModel.remove(listOf("a"), "zzz"))
        assertEquals(emptyList<String>(), FillerWordsModel.remove(listOf("a"), "a"))
        assertEquals(listOf("э-э", "эм"), FillerWordsModel.remove(seeded, "мм"), "the page shows мм without its mark")
    }
}
