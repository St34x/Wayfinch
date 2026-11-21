// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The built-in tables as the Voice page lists them, and the words he added, kept per language, joining the filter. */
class FillerTablesTest {
    private fun clean(
        code: String,
        extra: List<String>,
        text: String,
    ): String {
        val filter = FillerTables.filterFor(listOf(code), mapOf(code to FillerTables.shipped(code) + extra))
        return requireNotNull(filter) { "no table: $code" }.clean(text)
    }

    @Test
    fun `the built-in words of a language are the lines of its table, comments left out`() {
        val ru = FillerTables.builtIn("ru")
        assertTrue("э-э" in ru && "эм" in ru, "$ru")
        assertTrue("ну" !in ru && "ем" !in ru, "the ambiguous words are not built in")
        assertTrue(ru.none { it.startsWith("#") || it.isBlank() })
        listOf("ru", "uk", "en", "fr").forEach { assertTrue(FillerTables.builtIn(it).isNotEmpty(), it) }
        assertEquals(emptyList<String>(), FillerTables.builtIn("de"))
    }

    @Test
    fun `a built-in word with the unit mark is listed without the mark and still kept after a number`() {
        for (code in listOf("ru", "uk")) {
            val words = FillerTables.builtIn(code)
            assertTrue("мм" in words, "$code: $words")
            assertTrue(words.none { "@" in it || it != it.trim() }, "$code: $words")
            val filter = requireNotNull(FillerTables.filterFor(listOf(code)))
            assertSame("5 мм", filter.clean("5 мм"), code)
            assertEquals("Да", filter.clean("Мм, да"), code)
        }
    }

    @Test
    fun `the language of a tag is its first part in lower case, or none`() {
        assertEquals("ru", FillerTables.languageOf("RU-ru"))
        assertEquals("uk", FillerTables.languageOf("uk_UA"))
        assertEquals("en", FillerTables.languageOf("en"))
        assertNull(FillerTables.languageOf(""))
        assertNull(FillerTables.languageOf("1"))
        assertNull(FillerTables.languageOf("русский"))
    }

    @Test
    fun `the words he added join the table of their language and the filter then removes them`() {
        assertEquals("Привет", clean("ru", listOf("ну", "как бы"), "Ну, как бы, э-э, привет"))
        assertEquals("Ну, привет", clean("ru", emptyList(), "Ну, э-э, привет"), "none added: ну stays")
    }

    @Test
    fun `his words are never kept for the next stream and never apply while their language is not asked for`() {
        clean("ru", listOf("ну"), "Ну")
        val plain = requireNotNull(FillerTables.filterFor(listOf("ru")))
        assertEquals("Ну, привет", plain.clean("Ну, привет"))
        assertSame(plain, FillerTables.filterFor(listOf("ru")), "the table's own filter is kept")
        val lists = mapOf("ru" to FillerTables.shipped("ru"), "uk" to listOf("привет"))
        val ruOnly = requireNotNull(FillerTables.filterFor(listOf("ru"), lists))
        assertEquals("Привет", ruOnly.clean("Привет"), "words added for uk do not apply while uk is not asked for")
    }

    @Test
    fun `a language with no table filters the words of its list, and a list alone is the filter`() {
        // v4 (operator 2026-11-20 ~11:00) flips `a language with no table gets no filter even when he has words for
        // it`: the stored list is the only source, a shipped table only its seed
        val de = requireNotNull(FillerTables.filterFor(listOf("de"), mapOf("de" to listOf("äh"))))
        assertEquals("Hallo", de.clean("Äh, hallo"))
        assertNull(FillerTables.filterFor(listOf(""), mapOf("" to listOf("äh"))))
        assertNull(FillerTables.filterFor(listOf("ru"), mapOf("ru" to emptyList())), "an emptied list: no filter")
        val own = requireNotNull(FillerTables.filterFor(listOf("ru"), mapOf("ru" to listOf("ну"))))
        assertEquals("Э-э, привет", own.clean("Ну, э-э, привет"), "a deleted shipped word is not read from the table")
    }

    @Test
    fun `the shipped list keeps the unit mark, the built-in words show none, and only a table has one`() {
        assertTrue("мм @unit" in FillerTables.shipped("ru"))
        assertEquals(FillerTables.builtIn("ru").size, FillerTables.shipped("ru").size)
        assertEquals(FillerTables.shipped("ru"), FillerTables.shipped("RU-ru"))
        assertTrue(FillerTables.hasShipped("fr"))
        assertFalse(FillerTables.hasShipped("sv"))
    }
}
