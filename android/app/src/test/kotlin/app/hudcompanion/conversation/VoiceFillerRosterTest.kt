// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The v4 data model of the filler words (I-15b, operator 2026-11-20 ~11:00, design `voice-filler-words.md` section 4,
 * tests T1-T13): one stored list per language, the roster of languages, the first-start migration, and the filter of
 * the next stream built from the stored lists only.
 */
class VoiceFillerRosterTest {
    private class MemoryStorage : SettingsStorage {
        val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val storage = MemoryStorage()
    private val store = SettingsStore(storage, SettingsLog {})
    private val ruShipped = FillerTables.shipped("ru")

    private fun words(code: String) = FillerRoster.words(store, code)

    private fun stored(
        code: String,
        vararg words: String,
    ) = store.set(requireNotNull(SettingKeys.fillerWords(code)), words.toList())

    private fun said(text: String): String? = VoiceFillers(store).current()?.clean(text) ?: text

    @Test
    fun `T1 a first run with no stored words seeds the four shipped lists and the roster, enabled unchanged`() {
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("en"))
        FillerRoster.migrate(store)
        assertEquals(7, ruShipped.size, "ru ships 7 words")
        assertEquals(ruShipped, words("ru"))
        assertEquals(listOf("ru", "uk", "en", "fr"), FillerRoster.roster(store))
        assertEquals(listOf("en"), store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
    }

    @Test
    fun `T2 T3 his old words follow the shipped ones, a word equal to a shipped one in any case once`() {
        stored("ru", "ну", "как бы", "эм", "Э-Э".lowercase())
        FillerRoster.migrate(store)
        assertEquals(ruShipped + listOf("ну", "как бы"), words("ru"))
    }

    @Test
    fun `T4 T5 a switched-on code outside the four keeps its words and is appended to the roster`() {
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("ru", "sv", "de"))
        stored("sv", "öh")
        FillerRoster.migrate(store)
        assertEquals(listOf("ru", "uk", "en", "fr", "sv", "de"), FillerRoster.roster(store))
        assertEquals(listOf("öh"), words("sv"))
        assertEquals(emptyList<String>(), words("de"))
    }

    @Test
    fun `T6 the migration run twice, or again after a crash before the roster, gives the same result`() {
        stored("ru", "ну")
        FillerRoster.migrate(store)
        val once = storage.values.toMap()
        FillerRoster.migrate(store)
        assertEquals(once, storage.values)
        storage.values.remove(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER.name) // the crash: lists written, no roster
        FillerRoster.migrate(store)
        assertEquals(once, storage.values)
    }

    @Test
    fun `T7 an emptied roster survives a restart and is never seeded again`() {
        FillerRoster.migrate(store)
        FillerRoster.roster(store).forEach { FillerRoster.removeLanguage(store, it) }
        val restarted = SettingsStore(storage, SettingsLog {})
        FillerRoster.migrate(restarted)
        assertEquals(emptyList<String>(), FillerRoster.roster(restarted))
        assertEquals(emptyList<String>(), FillerRoster.words(restarted, "ru"))
    }

    @Test
    fun `T8 remove ru clears roster, enabled and list, and adding it again brings the shipped words, on`() {
        FillerRoster.migrate(store)
        stored("ru", "ну")
        FillerRoster.removeLanguage(store, "ru")
        assertFalse("ru" in FillerRoster.roster(store))
        assertFalse("ru" in store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals("", storage.values[requireNotNull(SettingKeys.fillerWords("ru")).name])
        assertTrue(FillerRoster.addLanguage(store, "ru"))
        assertEquals(ruShipped, words("ru"))
        assertEquals("ru", FillerRoster.roster(store).last())
        assertTrue("ru" in store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertFalse(FillerRoster.addLanguage(store, "ru"), "already in the roster")
        assertFalse(FillerRoster.addLanguage(store, "1a"), "no language code")
    }

    @Test
    fun `T9 restore sets the shipped list, is disabled when equal and does nothing without a shipped list`() {
        FillerRoster.migrate(store)
        assertTrue(FillerRoster.isDefault(store, "ru"))
        stored("ru", "ну")
        assertFalse(FillerRoster.isDefault(store, "ru"))
        FillerRoster.restoreDefault(store, "ru")
        assertEquals(ruShipped, words("ru"))
        FillerRoster.addLanguage(store, "sv")
        stored("sv", "öh")
        assertFalse(FillerTables.hasShipped("sv"))
        FillerRoster.restoreDefault(store, "sv")
        assertEquals(listOf("öh"), words("sv"))
    }

    @Test
    fun `T10 the text filtered before and after the migration is identical`() {
        val texts = listOf("Э-э, привет", "5 мм", "Мм, да", "Um, uh, hello", "Euh, bonjour", "Е-е, привіт", "Я ем")
        val before = texts.map { requireNotNull(FillerTables.filterFor(listOf("ru", "uk", "en", "fr"))).clean(it) }
        assertEquals(before, texts.map(::said))
        assertTrue(storage.values.containsKey(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER.name), "migrated")
    }

    @Test
    fun `T11 a deleted shipped word stays in the text`() {
        FillerRoster.migrate(store)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("ru"))
        assertEquals("Привет", said("Эм, привет"))
        store.set(requireNotNull(SettingKeys.fillerWords("ru")), words("ru").filter { it != "эм" })
        assertEquals("Эм, привет", said("Эм, привет"))
    }

    @Test
    fun `T12 an added language with no shipped table filters the words he typed`() {
        FillerRoster.migrate(store)
        assertTrue(FillerRoster.addLanguage(store, "sv"))
        assertEquals(emptyList<String>(), words("sv"))
        stored("sv", "öh")
        assertEquals("Hej", said("Öh, hej"))
    }

    @Test
    fun `T13 an empty roster or the filter off removes nothing and does not crash`() {
        FillerRoster.migrate(store)
        store.set(SettingKeys.VOICE_FILTER_FILLERS, false)
        assertNull(VoiceFillers(store).current())
        store.set(SettingKeys.VOICE_FILTER_FILLERS, true)
        FillerRoster.roster(store).forEach { FillerRoster.removeLanguage(store, it) }
        assertNull(VoiceFillers(store).current())
        assertEquals("Э-э, привет", said("Э-э, привет"))
    }
}
