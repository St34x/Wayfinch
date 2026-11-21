// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.ui.PageEntry
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.PageStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Where the Voice pages sit and what they may touch: the Voice row of Settings opens the Voice page, its `Filler
 * words` row opens the sub-page, the sub-page opens the page of any language of the roster (its code rides in the
 * saved page stack) and the `Other language` page; none of them reaches the network or the glasses link (his words
 * stay on the phone). Source checks in the style of `SettingsAutoTapTest`.
 */
class VoicePageWiringTest {
    private val pages = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages")
    private val ownNames =
        listOf(
            "VoiceModel.kt",
            "VoicePage.kt",
            "VoiceValueRows.kt",
            "FillerWordsPage.kt",
            "VoiceFillerWordsPage.kt",
            "VoiceAddLanguage.kt",
        )
    private val own = ownNames.map { File(pages, it) }
    private val shell = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/ShellActivity.kt")

    @Test
    fun `the Settings page has a Voice row under Glasses that opens the Voice page, and the shell builds it`() {
        val settings = File(pages, "SettingsPage.kt").readText()
        // SET-1: the Voice row is the Assistant section of the settings tree, after the Glasses section
        val glasses = settings.indexOf("page(R.string.app_settings_glasses, PageId.GLASSES)")
        val voice = settings.indexOf("listOf(page(R.string.app_settings_voice, PageId.VOICE))")
        assertTrue(glasses in 0 until voice, "the Voice row follows the Glasses row")
        assertTrue("header = context.getString(R.string.app_settings_section_assistant)" in settings, "its section")
        assertTrue("chevronRow(context, style, context.getString(title)) { open(to) }" in settings, "a chevron row")
        val text = shell.readText()
        assertTrue("PageId.VOICE to { VoicePage.build(this, style, ::open, ::back) }" in text)
        assertTrue("PageId.FILLER_WORDS to { VoiceFillerWordsPage.build(this, style, ::openCoded, ::back) }" in text)
        assertTrue("PageId.OTHER_LANGUAGE to { OtherLanguagePage.build(this, style, ::openCoded, ::back) }" in text)
        assertTrue("FillerWordsPage.build(this, style, checkNotNull(entry.code), ::back)" in text)
    }

    @Test
    fun `the Voice page has one Filler words row that opens the sub-page, then the window and speech cards`() {
        val page = File(pages, "VoicePage.kt").readText()
        assertTrue("R.string.app_voice_filler_row" in page && "open(PageId.FILLER_WORDS)" in page)
        assertTrue("RowTrailing.Value(value, chevron = true)" in page, "a value and a chevron")
        val filler = page.indexOf("frame.addBlock(filler)")
        val window = page.indexOf("frame.addSection(context.getString(R.string.app_voice_window_header))")
        assertTrue(filler in 0 until window, "the filler card stands first")
        assertTrue("R.string.app_voice_filler_value_off" in page && "R.plurals.app_voice_filler_value_on" in page)
        assertTrue("R.string.app_voice_filler_value_none" in page)
        assertFalse("app_voice_lang_own_" in page || "FillerTables.builtIn" in page, "no fixed language rows (v4)")
    }

    @Test
    fun `the sub-page lists the roster with a switch and a chevron per row and opens each language page`() {
        val page = File(pages, "VoiceFillerWordsPage.kt").readText()
        assertTrue("for (code in roster) card.addRow(languageRow(code, code in listed, filter))" in page)
        assertTrue("go(PageId.FILLER_LANGUAGE, code)" in page, "a row opens the page of its language")
        assertTrue("FillerLanguagesModel.set(store, code, !switch.on)" in page, "the switch edits the list only")
        assertTrue("row.indexOfChild(row.chevronView)" in page, "the switch stands before the chevron")
        assertTrue("LanguageNames.entryOf(code, FillerWordsPage.uiLocale(context))?.native" in page, "its own name")
        assertTrue("card.addRow(addRow(filter))" in page && "AddLanguageSheet(" in page, "Add language last")
        assertTrue("go(PageId.OTHER_LANGUAGE, null)" in page, "Other… opens the Other language page")
        assertTrue("VoiceValueRows.dim(row, live, live)" in page, "the master off dims every row")
    }

    @Test
    fun `a language page carries its code in the page stack and survives a process death`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.VOICE)
        nav.push(PageId.FILLER_WORDS)
        nav.push(PageId.FILLER_LANGUAGE, "sv")
        assertFalse(nav.barShown)
        assertEquals(PageId.FILLER_LANGUAGE, nav.top)
        val saved = nav.encode()
        assertEquals("SETTINGS|HOME|ASSISTANT|PLUGINS|SETTINGS,VOICE,FILLER_WORDS,FILLER_LANGUAGE:sv", saved)
        val back = PageStack.decode(saved)
        assertEquals(saved, back.encode(), "the pages survive a process death")
        assertEquals(PageEntry(PageId.FILLER_LANGUAGE, "sv"), back.pages(PageId.SETTINGS).last())
        nav.back()
        assertEquals(PageId.FILLER_WORDS, nav.top)
        nav.back()
        assertEquals(PageId.VOICE, nav.top)
        nav.back()
        assertEquals(PageId.SETTINGS, nav.top)
        assertTrue(nav.barShown)
    }

    @Test
    fun `only the language page takes a code, and a saved stack with a bad code starts fresh`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        assertThrows(IllegalArgumentException::class.java) { nav.push(PageId.FILLER_LANGUAGE) }
        assertThrows(IllegalArgumentException::class.java) { nav.push(PageId.FILLER_LANGUAGE, "x") }
        assertThrows(IllegalArgumentException::class.java) { nav.push(PageId.VOICE, "sv") }
        assertEquals(listOf(PageId.FILLER_LANGUAGE), PageId.entries.filter { it.coded })
        assertNull(PageEntry.decode("FILLER_LANGUAGE"))
        assertNull(PageEntry.decode("FILLER_LANGUAGE:Sv1"))
        assertNull(PageEntry.decode("VOICE:sv"))
        val fresh = PageStack().encode()
        listOf("FILLER_LANGUAGE", "FILLER_LANGUAGE:", "FILLER_LANGUAGE:toolong", "OTHER_LANGUAGE:sv").forEach {
            assertEquals(fresh, PageStack.decode("SETTINGS|HOME|ASSISTANT|PLUGINS|SETTINGS,$it").encode(), it)
        }
    }

    @Test
    fun `the Voice pages write only the voice and the window keys and the words of their language`() {
        val key = Regex("SettingKeys\\.([A-Za-z_]+)")
        val used = own.flatMap { f -> key.findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertEquals(
            setOf(
                "VOICE_FILTER_FILLERS",
                "VOICE_FILLER_LANGUAGES",
                "VOICE_CONTINUE_AFTER_REPLY",
                "VOICE_FOLLOW_UP_SILENCE_S",
                "VOICE_REPLY_HOLD_S",
                "VOICE_KEY_WAIT_MS",
                "LINK_NATIVE_AI_PAGE_BEAT",
                "fillerWords",
                "normalFillerWord",
            ),
            used,
        )
    }

    @Test
    fun `the Voice pages never reach the network, the glasses link or another app`() {
        val banned = listOf("java.net", "okhttp", "Socket", "HttpURLConnection")
        val glasses = listOf("hudcompanion.glasses", "GlassesControls")
        val more = listOf("LinkChannel", "Intent", "ContentResolver", "SharedPreferences", "hudcompanion.hermeslink")
        for (file in own) {
            val text = file.readText()
            for (word in banned + glasses + more) assertFalse(word in text, "${file.name} names $word")
        }
    }

    @Test
    fun `the language page edits its one stored list and reads the shipped table only for Restore`() {
        // v4 (operator 2026-11-20 ~11:00): was `the language page reads the built-in words from the table the filter
        // reads`; one list per language, the shipped table is the Restore source and says `has a shipped list`
        val page = File(pages, "FillerWordsPage.kt").readText()
        assertFalse("FillerTables.builtIn" in page, "no built-in / own split")
        assertTrue("FillerTables.hasShipped(language)" in page && "FillerRoster.restoreDefault" in page)
        assertFalse("readText" in page || "getResource" in page || "assets" in page, "no copy of the table")
        assertTrue("SettingKeys.fillerWords(language)" in page, "the list of that language only")
    }

    @Test
    fun `Add language and Other language add through the roster and open the new language's page`() {
        val add = File(pages, "VoiceAddLanguage.kt").readText()
        assertTrue("LanguageNames.all(FillerWordsPage.uiLocale(context))" in add, "every platform language")
        assertTrue("LanguageNames.matches(entry, query)" in add, "the search")
        assertTrue("R.string.app_voice_add_added" in add && "R.string.app_voice_add_other" in add)
        assertTrue("LanguageNames.codeOf(field.value, FillerRoster.roster(store), ui)" in add, "the typed code")
        assertTrue("FillerRoster.addLanguage(store, code)" in add && "go(PageId.FILLER_LANGUAGE, code)" in add)
        assertTrue("FillerWordsPage.adder(style, field" in add, "the same field and Add as the language page")
        val sub = File(pages, "VoiceFillerWordsPage.kt").readText()
        assertTrue("FillerRoster.addLanguage(store, code)" in sub, "a pick adds the language")
    }

    @Test
    fun `the header over the languages reads Languages and not the title of the master switch`() {
        val strings = File(androidRoot, "app/src/main/res/values/strings_voice.xml").readText()
        val tag = Regex("""<string name="(\w+)">([^<]*)</string>""")
        val titles = tag.findAll(strings).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals("Languages", titles["app_voice_languages_header"])
        assertEquals("Remove filler words", titles["app_voice_filter"], "the master switch keeps its title")
        assertEquals("Filler words", titles["app_voice_filler_row"])
    }

    @Test
    fun `no stepper anywhere on the Voice pages, the numbers are value rows that open the kit sheet`() {
        assertFalse(File(pages, "StepperRow.kt").exists(), "the stepper row is gone")
        for (file in own) {
            val text = file.readText()
            assertFalse("Stepper" in text || "enabledSteps" in text, "${file.name} has a stepper")
        }
        val strings = File(androidRoot, "app/src/main/res/values/strings_voice.xml").readText()
        assertFalse("app_voice_step_" in strings, "no +/- strings")
        val rows = File(pages, "VoiceValueRows.kt").readText()
        val value = "RowTrailing.Value(label(setting, store.get(setting.key)), chevron = true)"
        assertTrue(value in rows, "a value and a chevron")
        assertTrue("KitSheet(context, style, KitSheetSpec(name, choices = choices))" in rows, "the kit's bottom sheet")
        assertTrue("sheet?.dismiss()" in rows, "a sheet never outlives its page")
        val page = File(pages, "VoicePage.kt").readText()
        assertTrue("numbers.windowCard(continueRow(kit), beatRow(kit))" in page && "numbers.speechCard()" in page)
    }

    @Test
    fun `the follow-up row follows the switch and the list is in one place`() {
        val rows = File(pages, "VoiceValueRows.kt").readText()
        assertTrue("VoiceModel.followUpActive(continuing)" in rows, "dimmed while Continue after reply is off")
        assertTrue("keep.onChange = { on ->" in rows, "the switch draws the waits again")
        val listings = pages.walkTopDown().filter { it.isFile && "listOf(5, 10, 15, 20, 25, 30)" in it.readText() }
        assertEquals(listOf("VoiceModel.kt"), listings.map { it.name }.toList(), "one place for the list")
    }
}
