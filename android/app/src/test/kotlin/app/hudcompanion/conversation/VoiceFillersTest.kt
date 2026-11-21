// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Which filler filter a speech stream gets: the union, over the listed languages, of each built-in table and the words
 * he added for that language; never the UI language.
 */
class VoiceFillersTest {
    private class MemoryStorage : SettingsStorage {
        private val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val store = SettingsStore(MemoryStorage(), SettingsLog {})
    private val lines = mutableListOf<String>()
    private val fillers = VoiceFillers(store) { lines += it }

    private fun said(text: String): String? = fillers.current()?.clean(text)

    @Test
    fun `by default the tables of ru, uk, en and fr apply together to one stream`() {
        assertEquals("Привет", said("Э-э, привет"))
        assertEquals("Hello", said("Um, uh, hello"))
        assertEquals("Привіт", said("Е-е, привіт"))
        assertEquals("Bonjour", said("Euh, bonjour"))
        assertEquals("Я хотел, I mean, сказать", said("Э-э, я хотел, um, I mean, euh, сказать"))
        assertEquals("Я ем яблоко", said("Я ем яблоко"))
    }

    @Test
    fun `the listed languages decide, and a listed language with no words gets no filter`() {
        // v4 (operator 2026-11-20 ~11:00): was `... a list with no table gets no filter`; the words decide, not a table
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("en"))
        assertEquals("Hello", said("Um, hello"))
        assertEquals("Э-э, привет", said("Э-э, привет"), "ru is not listed")
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("de", "ru"))
        assertEquals("Привет", said("Э-э, привет"))
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("de", "es"))
        assertNull(fillers.current())
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, emptyList())
        assertNull(fillers.current())
    }

    @Test
    fun `switched off, no stream gets a filter`() {
        store.set(SettingKeys.VOICE_FILTER_FILLERS, false)
        assertNull(fillers.current())
        store.set(SettingKeys.VOICE_FILTER_FILLERS, true)
        assertNotNull(fillers.current())
    }

    @Test
    fun `the session logs the languages and the table size once, and again only when the selection changes`() {
        repeat(3) { fillers.current() }
        val size = requireNotNull(fillers.current()).size
        assertEquals(listOf("voice: fillers langs=ru,uk,en,fr table_words=$size"), lines)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("fr", "en"))
        repeat(2) { fillers.current() }
        assertEquals(2, lines.size)
        assertEquals("voice: fillers langs=fr,en table_words=${requireNotNull(fillers.current()).size}", lines[1])
    }

    private fun mine(
        language: String,
        vararg words: String,
    ) = store.set(requireNotNull(SettingKeys.fillerWords(language)), words.toList())

    @Test
    fun `his words of every listed language join the union, those of a language not listed do not`() {
        mine("ru", "ну", "как бы")
        mine("en", "like")
        assertEquals("Привет", said("Ну, как бы, э-э, привет"))
        assertEquals("Привет", said("Like, привет"), "one union: his english word goes from a russian sentence too")
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("en"))
        assertEquals("Hello", said("Like, um, hello"))
        assertEquals("Ну, hello", said("Ну, hello"), "ru is not listed: his russian words do not apply")
    }

    @Test
    fun `his words are read again for every stream and do nothing while the filter is off`() {
        assertEquals("Ну, привет", said("Ну, привет"))
        mine("ru", "ну")
        assertEquals("Привет", said("Ну, привет"))
        mine("ru")
        assertEquals("Ну, привет", said("Ну, привет"))
        mine("ru", "ну")
        store.set(SettingKeys.VOICE_FILTER_FILLERS, false)
        assertNull(fillers.current())
    }

    @Test
    fun `a listed language with no table filters the words of its stored list`() {
        // v4 (operator 2026-11-20 ~11:00) flips I-15's `a listed language with no table gets no filter even when he
        // has words for it`: words and no shipped table DO filter (the stored list is the only source)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, listOf("de"))
        mine("de", "äh")
        assertEquals("Hallo", said("Äh, hallo"))
    }

    @Test
    fun `a word he adds is counted in the next log line, and the line names no word`() {
        val size = requireNotNull(fillers.current()).size
        val uk = requireNotNull(SettingKeys.fillerWords("uk"))
        store.set(uk, store.get(uk) + "ну-ну")
        assertEquals(size + 1, requireNotNull(fillers.current()).size)
        assertEquals("voice: fillers langs=ru,uk,en,fr table_words=${size + 1}", lines.last())
        assertTrue(lines.none { "ну" in it })
    }
}
