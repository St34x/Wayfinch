// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

import java.util.concurrent.ConcurrentHashMap

/**
 * The shipped filler tables and the filter built from word lists. One UTF-8 text file per language under `fillers/`
 * next to this class (`ru`, `uk`, `en`, `fr`), one base spelling per line (held letters and repeats are
 * [FillerFilter]'s rule), `#` starts a comment. Since v4 of I-15b (operator 2026-11-20 ~11:00) a shipped table is only
 * the seed of a language's stored list, the source of `Restore default words` and the answer to `has this language a
 * shipped list` ([shipped], [hasShipped]); the phone filters with the STORED lists it hands to [filterFor]. A filter is
 * the union of the lists of the languages asked for, because he switches languages mid-sentence; so a table holds
 * only words that are never anything else in ANY of those languages (the Russian verb `ем`, the English verb `hum`,
 * `ну`, `типа`, `like`, `ben` are in none).
 */
public object FillerTables {
    private const val DIR = "fillers/"
    private val language = Regex("[a-z]{2,3}")
    private val tables = ConcurrentHashMap<String, List<String>>()

    @Volatile
    private var last: Pair<List<Pair<String, List<String>>>, FillerFilter>? = null

    /** The language part of [tag] (a BCP 47 tag or a bare language, any case: `ru`, `RU-ru`, `uk_UA`), or null. */
    public fun languageOf(tag: String): String? =
        tag
            .lowercase()
            .substringBefore('-')
            .substringBefore('_')
            .takeIf { language.matches(it) }

    /**
     * The shipped words of [code] as the page lists them: the lines of its table in the file's order, a table mark
     * (` @unit`) left out; empty when the language has no table.
     */
    public fun builtIn(code: String): List<String> = shipped(code).map { it.removeSuffix(UNIT_MARK).trimEnd() }

    /**
     * The shipped list of [tag] (see [languageOf]) as a stored list keeps it: the table lines in the file's order, a
     * ` @unit` mark kept; empty when the language has no table. The seed of a new list and the Restore source.
     */
    public fun shipped(tag: String): List<String> = languageOf(tag)?.let(::table).orEmpty()

    /** Whether [tag] has a shipped table (only such a language has `Restore default words`). */
    public fun hasShipped(tag: String): Boolean = shipped(tag).isNotEmpty()

    /**
     * The union filter of [languages] (tags as for [languageOf]), in their order, each once: for each of them the
     * words of its list in [lists] (keyed by tag or code; a malformed word is skipped). Only these lists apply, a
     * language needs no shipped table (v4); a language not asked for adds nothing. [lists] defaults to the shipped
     * lists, the first-run seed, for a caller with no settings. Null when no listed language has a word. The last
     * filter is kept while the lists stay the same.
     */
    public fun filterFor(
        languages: Collection<String>,
        lists: Map<String, Collection<String>> = languages.associateWith(::shipped),
    ): FillerFilter? {
        val byCode = lists.entries.groupBy({ languageOf(it.key) }, { it.value }).filterKeys { it != null }
        val found =
            languages
                .mapNotNull(::languageOf)
                .distinct()
                .map { code -> code to byCode[code].orEmpty().flatMap { parse(it.joinToString("\n")) }.distinct() }
                .filter { it.second.isNotEmpty() }
        val kept = last?.takeIf { it.first == found }?.second
        val words = { found.flatMap { it.second } }
        val filter = kept ?: if (found.isEmpty()) null else FillerFilter(words(), found.map { it.first })
        if (filter == null || filter.size == 0) return null
        last = found to filter
        return filter
    }

    private fun table(code: String): List<String>? = tables[code] ?: load(code)?.also { tables[code] = it }

    private fun load(code: String): List<String>? {
        val stream = FillerTables::class.java.getResourceAsStream(DIR + code + ".txt")
        return stream?.use { it.readBytes().toString(Charsets.UTF_8) }?.let(::parse)
    }

    private fun parse(text: String): List<String> =
        text
            .lineSequence()
            .map { it.substringBefore('#').trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toList()
}
