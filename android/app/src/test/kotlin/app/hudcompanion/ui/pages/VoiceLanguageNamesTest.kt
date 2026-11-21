// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

/**
 * The Add language list and the `Other language` code check of v4 (I-15b, operator 2026-11-20 ~11:00; design
 * `voice-filler-words.md` section 2, tests T14 and T15): names from the platform, search by code, UI or native name
 * with case and accents ignored, a roster language marked as added.
 */
class VoiceLanguageNamesTest {
    private val ui = Locale.ENGLISH
    private val all = LanguageNames.all(ui)

    private fun found(query: String) = all.filter { LanguageNames.matches(it, query) }

    @Test
    fun `T14 sv finds Swedish, cest finds Czech by its native name, any case`() {
        val sv = found("sv")
        assertTrue(sv.any { it.code == "sv" && it.label == "Swedish (Svenska)" }, "${sv.map { it.label }}")
        assertTrue(found("cest").any { it.code == "cs" }, "${found("cest").map { it.label }}")
        assertTrue(found("SVENSKA").any { it.code == "sv" })
        assertEquals(all, found(""), "no text: the whole list")
        assertTrue(found("zzzz").isEmpty(), "no match: only Other… stays, a row of the page")
    }

    @Test
    fun `T14 the list is A-Z by the UI name, a name the same twice is shown once, and roster codes are known`() {
        val names = all.map { it.name }
        assertEquals(names.sortedWith(java.text.Collator.getInstance(ui)), names)
        assertEquals("English", all.first { it.code == "en" }.label)
        val roster = listOf("ru", "uk", "en", "fr")
        assertEquals(4, all.count { it.code in roster }, "a roster language is a row, drawn as Added")
        assertTrue(all.size > 100, "every language the platform knows: ${all.size}")
    }

    @Test
    fun `the typed letters are marked where the title first holds them, case and accents ignored`() {
        val swedish = all.first { it.code == "sv" }.label
        val czech = all.first { it.code == "cs" }.label
        assertEquals("Sv", LanguageNames.marked(swedish, "sv")?.let { swedish.substring(it) }, "frame 7: Svenska")
        assertEquals("Svenska", LanguageNames.marked(swedish, " SVENSKA ")?.let { swedish.substring(it) })
        assertEquals("Češt", LanguageNames.marked(czech, "cest")?.let { czech.substring(it) }, czech)
        assertEquals("ish", LanguageNames.marked(swedish, "ish")?.let { swedish.substring(it) }, "the first place only")
        assertNull(LanguageNames.marked(czech, "cs"), "a match by the code alone marks nothing in the title")
        assertNull(LanguageNames.marked(swedish, ""), "no text: no mark")
        assertNull(LanguageNames.marked(swedish, "zzzz"))
    }

    @Test
    fun `T15 Other accepts sv and pt-BR as their language part, rejects x, 1a and a code in the roster`() {
        val roster = listOf("ru", "uk", "en", "fr")
        assertEquals("sv" to null, LanguageNames.codeOf("sv", roster, ui))
        assertEquals("pt" to null, LanguageNames.codeOf("pt-BR", roster, ui))
        assertEquals("pt" to null, LanguageNames.codeOf(" pt_br ", roster, ui))
        assertEquals(null to CodeProblem.NOT_A_CODE, LanguageNames.codeOf("x", roster, ui))
        assertEquals(null to CodeProblem.NOT_A_CODE, LanguageNames.codeOf("1a", roster, ui))
        assertEquals(null to CodeProblem.ALREADY, LanguageNames.codeOf("fr", roster, ui))
        assertEquals(null to CodeProblem.ALREADY, LanguageNames.codeOf("EN-gb", roster, ui))
        assertNull(LanguageNames.entryOf("qqq", ui), "a code the platform has no name for")
        assertFalse(LanguageNames.entryOf("sv", ui)?.native.isNullOrEmpty())
    }
}
