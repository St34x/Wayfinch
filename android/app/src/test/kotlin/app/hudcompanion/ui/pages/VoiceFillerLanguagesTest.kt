// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.conversation.VoiceFillers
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
 * The language switches (as changed by v4, operator 2026-11-20 ~11:00) as the model behind them: each one edits
 * `voice.filler_languages`, a subset of the roster in roster order, and nothing else. JVM only, no view. (Was: the
 * four fixed switch rows of the Voice page; v4 makes them the rows of the roster.)
 */
class VoiceFillerLanguagesTest {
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
    private val all = listOf("ru", "uk", "en", "fr")

    private fun said(text: String): String? = VoiceFillers(store).current()?.clean(text)

    @Test
    fun `after the first start the four languages have a row and are on`() {
        FillerRoster.migrate(store)
        assertEquals(all, FillerRoster.roster(store))
        val listed = store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
        assertEquals(all, listed)
        all.forEach { assertTrue(FillerLanguagesModel.isOn(listed, it), it) }
    }

    @Test
    fun `a switch turned off removes only its language from the setting`() {
        all.forEach { code ->
            val fresh = SettingsStore(MemoryStorage(), SettingsLog {})
            val now = FillerLanguagesModel.set(fresh, code, false)
            assertEquals(all - code, now, "off $code")
            assertEquals(all - code, fresh.get(SettingKeys.VOICE_FILLER_LANGUAGES))
            assertFalse(FillerLanguagesModel.isOn(now, code))
            (all - code).forEach { assertTrue(FillerLanguagesModel.isOn(now, it), "$it stays on with $code off") }
        }
    }

    @Test
    fun `a switch turned on adds its language back in the order of the roster, once`() {
        FillerLanguagesModel.set(store, "uk", false)
        FillerLanguagesModel.set(store, "ru", false)
        assertEquals(listOf("en", "fr"), store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertEquals(listOf("ru", "en", "fr"), FillerLanguagesModel.set(store, "ru", true))
        assertEquals(all, FillerLanguagesModel.set(store, "uk", true))
        assertEquals(all, FillerLanguagesModel.set(store, "uk", true), "on twice adds nothing twice")
        assertEquals(all, store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
    }

    @Test
    fun `the switched-on languages stay a subset of the roster in its order, an added one included`() {
        val roster = listOf("ru", "en", "sv")
        assertEquals(listOf("ru", "en", "sv"), FillerLanguagesModel.switched(listOf("sv", "en"), "ru", true, roster))
        assertEquals(listOf("en"), FillerLanguagesModel.switched(listOf("en", "de"), "fr", false, roster), "de: no row")
        assertEquals(listOf("en"), FillerLanguagesModel.switched(listOf("en"), "de", true, roster), "never outside")
    }

    @Test
    fun `the stored list survives a restart`() {
        FillerLanguagesModel.set(store, "ru", false)
        FillerLanguagesModel.set(store, "fr", false)
        assertEquals("uk,en", storage.values["voice.filler_languages"])
        val restarted = SettingsStore(storage, SettingsLog {})
        assertEquals(listOf("uk", "en"), restarted.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        FillerLanguagesModel.set(restarted, "ru", true)
        val again = SettingsStore(storage, SettingsLog {})
        assertEquals(listOf("ru", "uk", "en"), again.get(SettingKeys.VOICE_FILLER_LANGUAGES))
    }

    @Test
    fun `with all four off the setting is empty and the filter gives nothing, on again it works`() {
        all.forEach { FillerLanguagesModel.set(store, it, false) }
        assertEquals(emptyList<String>(), store.get(SettingKeys.VOICE_FILLER_LANGUAGES))
        assertNull(VoiceFillers(store).current())
        FillerLanguagesModel.set(store, "en", true)
        assertEquals("Hello", said("Um, hello"))
    }

    @Test
    fun `a language switched off stops filtering at the next stream and the other three go on`() {
        assertEquals("Привет", said("Э-э, привет"))
        FillerLanguagesModel.set(store, "ru", false)
        assertEquals("Э-э, привет", said("Э-э, привет"), "ru is off")
        assertEquals("Hello", said("Um, hello"))
        assertEquals("Bonjour", said("Euh, bonjour"))
        assertEquals("Привіт", said("Е-е, привіт"))
        FillerLanguagesModel.set(store, "ru", true)
        assertEquals("Привет", said("Э-э, привет"))
    }

    @Test
    fun `the words of a language follow its switch and the switch never edits them`() {
        FillerRoster.migrate(store)
        val own = requireNotNull(SettingKeys.fillerWords("ru"))
        store.set(own, store.get(own) + "ну")
        assertEquals("Привет", said("Ну, привет"))
        FillerLanguagesModel.set(store, "ru", false)
        assertEquals("Ну, привет", said("Ну, привет"), "the words of a switched-off language do not apply")
        assertTrue("ну" in store.get(own), "its words are kept")
        FillerLanguagesModel.set(store, "ru", true)
        assertEquals("Привет", said("Ну, привет"))
    }

    @Test
    fun `a switch writes nothing but the language list`() {
        FillerRoster.migrate(store)
        val before = storage.values.toMap()
        FillerLanguagesModel.set(store, "uk", false)
        assertEquals(before.keys - "voice.filler_languages", storage.values.keys - "voice.filler_languages")
        assertEquals(before - "voice.filler_languages", storage.values - "voice.filler_languages")
        assertEquals("ru,en,fr", storage.values["voice.filler_languages"])
    }

    @Test
    fun `the Voice row counts the switched-on languages of the roster only`() {
        FillerRoster.migrate(store)
        assertEquals(4, FillerLanguagesModel.onCount(store))
        FillerLanguagesModel.set(store, "uk", false)
        assertEquals(3, FillerLanguagesModel.onCount(store))
        FillerRoster.addLanguage(store, "sv")
        assertEquals(4, FillerLanguagesModel.onCount(store), "an added language is on")
        FillerRoster.removeLanguage(store, "ru")
        assertEquals(3, FillerLanguagesModel.onCount(store))
        listOf("en", "fr", "sv").forEach { FillerLanguagesModel.set(store, it, false) }
        assertEquals(0, FillerLanguagesModel.onCount(store), "no language on")
        val stray = SettingsStore(MemoryStorage(), SettingsLog {})
        FillerRoster.migrate(stray)
        stray.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("ru", "de"))
        assertEquals(1, FillerLanguagesModel.onCount(stray), "a switched-on code outside the roster is no row")
    }
}
