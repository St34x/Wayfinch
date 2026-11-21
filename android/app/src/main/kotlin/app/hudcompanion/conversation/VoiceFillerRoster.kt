// SPDX-License-Identifier: Apache-2.0
@file:Suppress("MatchingDeclarationName", "ktlint:standard:filename") // VoiceFiller*.kt: the row's file pattern

package app.hudcompanion.conversation

import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * The filler languages of v4 (I-15b, operator 2026-11-20 ~11:00; design `voice-filler-words.md` section 4): which
 * languages have a row (`voice.filler_languages_roster`, ordered), which of them are switched on
 * (`voice.filler_languages`, always a subset in roster order) and the ONE word list of each
 * (`voice.filler_words.<code>`). Every language is equal: any one can be added or removed, ru, uk, en and fr live only
 * in the first-start seed. A shipped table is the seed of a list and the Restore source, never a second list.
 */
internal object FillerRoster {
    /** The first-start languages, in the page's order (the only place of these four codes). */
    private val SEED = listOf("ru", "uk", "en", "fr")

    /**
     * The first start of v4, before the filter reads a list: for each of [SEED], the switched-on languages and every
     * code with a stored list, the list becomes the shipped words then the stored ones, a duplicate (any case) once;
     * the roster is written LAST, so a crash between the writes is repaired by the next run with the same result.
     * Does nothing once a roster is stored (an emptied one included). [stored] are the codes that have a stored list
     * (the store cannot list its keys); the four, the switched-on ones and [stored] are checked.
     */
    fun migrate(
        store: SettingsStore,
        stored: Collection<String> = emptyList(),
    ) {
        if (SettingKeys.FILLER_ROSTER_UNSET !in store.get(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER)) return
        val enabled = store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
        val codes = (SEED + enabled + stored).filter { SettingKeys.fillerWords(it) != null }.distinct()
        for (code in codes) {
            val key = keyOf(code)
            // the shipped words first, then the stored ones, a duplicate (mark and case ignored) once
            store.set(key, (FillerTables.shipped(code) + store.get(key)).distinctBy(::plain))
        }
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER, codes)
    }

    /** The languages that have a row, in order (empty until [migrate] ran). */
    fun roster(store: SettingsStore): List<String> =
        store.get(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER).filter { it != SettingKeys.FILLER_ROSTER_UNSET }

    /** The stored list of [code] as kept (a seeded table line keeps its ` @unit` mark). */
    fun words(
        store: SettingsStore,
        code: String,
    ): List<String> = SettingKeys.fillerWords(code)?.let(store::get).orEmpty()

    /**
     * Adds [code] (any tag; its language part counts): it joins the roster and the switched-on languages, its list is
     * the shipped table or empty. False, and nothing written, for no language code or one already in the roster.
     */
    fun addLanguage(
        store: SettingsStore,
        code: String,
    ): Boolean {
        val language = FillerTables.languageOf(code)
        migrate(store)
        val roster = roster(store)
        if (language == null || language in roster || SettingKeys.fillerWords(language) == null) return false
        store.set(keyOf(language), FillerTables.shipped(language))
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, store.get(SettingKeys.VOICE_FILLER_LANGUAGES) + language)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER, roster + language)
        return true
    }

    /** Removes [code]: it leaves the roster and the switched-on languages, its list is cleared. */
    fun removeLanguage(
        store: SettingsStore,
        code: String,
    ) {
        migrate(store)
        SettingKeys.fillerWords(code)?.let { store.set(it, emptyList()) }
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES, store.get(SettingKeys.VOICE_FILLER_LANGUAGES) - code)
        store.set(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER, roster(store) - code)
    }

    /** Sets the list of [code] back to its shipped table; does nothing for a language with none. */
    fun restoreDefault(
        store: SettingsStore,
        code: String,
    ) {
        if (FillerTables.hasShipped(code)) store.set(keyOf(code), FillerTables.shipped(code))
    }

    /** Whether the list of [code] is its shipped table as it is (then `Restore default words` is disabled). */
    fun isDefault(
        store: SettingsStore,
        code: String,
    ): Boolean = words(store, code) == FillerTables.shipped(code)

    private fun keyOf(code: String): SettingKey<List<String>> = requireNotNull(SettingKeys.fillerWords(code))

    /** [word] without its ` @unit` mark, in lower case: what the page shows and duplicates compare. */
    fun plain(word: String): String = word.removeSuffix(UNIT).trimEnd().lowercase()

    private const val UNIT = " @unit"
}
