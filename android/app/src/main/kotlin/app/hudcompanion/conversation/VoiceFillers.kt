// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * Which filler filter the next speech stream gets (v4 of I-15b, operator 2026-11-20 ~11:00): the union, over the
 * languages in `voice.filler_languages` (he switches languages mid-conversation, so the app's UI language plays no
 * part), of each language's STORED list (`voice.filler_words.<language>`, seeded from the shipped table, then edited
 * by him); a language needs no shipped table; none when `voice.filter_fillers` is off, no language is switched on or
 * no switched-on list has a word. The first-start seeding of [FillerRoster.migrate] runs before the first read. Read
 * again for every stream, so a changed setting or word applies from the next one. [trace] gets
 * `voice: fillers langs=<codes> table_words=<n>` for the first filter of the session and again only when the
 * selection changes (codes and a count, never a word).
 */
internal class VoiceFillers(
    private val store: SettingsStore,
    private val trace: (String) -> Unit = {},
) {
    private var logged: String? = null

    @Synchronized
    fun current(): FillerFilter? {
        FillerRoster.migrate(store)
        if (!store.get(SettingKeys.VOICE_FILTER_FILLERS)) return null
        val languages = store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
        val filter = FillerTables.filterFor(languages, languages.associateWith { FillerRoster.words(store, it) })
        if (filter != null) note(filter)
        return filter
    }

    private fun note(filter: FillerFilter) {
        val line = "voice: fillers langs=${filter.languages.joinToString(",")} table_words=${filter.size}"
        if (line != logged) {
            logged = line
            trace(line)
        }
    }
}
