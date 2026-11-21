// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.audio.stt.FillerTables
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * One language of the Add language list (I15B-ADD-1): its [code], its [name] in the UI language and its [native] name,
 * both from the platform (`java.util.Locale`), never from a table of ours.
 */
internal class LanguageEntry(
    val code: String,
    val name: String,
    val native: String,
) {
    /** The row title: `Italian (Italiano)`, a name that is the same twice once (`English`). */
    val label: String get() = if (name.equals(native, ignoreCase = true)) name else "$name ($native)"
}

/** Why a typed language code of the `Other language` page was not taken. */
internal enum class CodeProblem { NOT_A_CODE, ALREADY }

/**
 * The language names of the Filler words pages (v4 of I-15b, operator 2026-11-20 ~11:00): the searchable list of every
 * language the platform knows (A-Z by the UI name; no Soniox-first order until a Researcher verifies that list) and the
 * check of a code typed on the `Other language` page. Pure JVM, no view.
 */
internal object LanguageNames {
    private val accents = Regex("\\p{M}+")

    /** [code]'s entry in the UI language [ui], or null when the platform has no name for it. */
    fun entryOf(
        code: String,
        ui: Locale,
    ): LanguageEntry? {
        val locale = Locale.forLanguageTag(code)
        val name = locale.getDisplayLanguage(ui)
        if (name.isEmpty() || name.equals(code, ignoreCase = true)) return null
        val native = locale.getDisplayLanguage(locale).ifEmpty { name }
        return LanguageEntry(code, capital(name, ui), capital(native, locale))
    }

    /** Every language of `Locale.getISOLanguages()` that has a name, A-Z by its name in [ui]. */
    fun all(ui: Locale): List<LanguageEntry> {
        val order = Collator.getInstance(ui)
        return Locale
            .getISOLanguages()
            .mapNotNull { entryOf(it, ui) }
            .sortedWith { a, b -> order.compare(a.name, b.name) }
    }

    /** Whether [entry] stays for the search text [query]: its code, name or native name contains it (case, accents). */
    fun matches(
        entry: LanguageEntry,
        query: String,
    ): Boolean {
        val wanted = fold(query.trim())
        return wanted.isEmpty() || listOf(entry.code, entry.name, entry.native).any { wanted in fold(it) }
    }

    /**
     * The letters of the row title [label] that the search text [query] marks (design section 2.2, frame 7: `Sv` of
     * `Swedish (Svenska)`): the first place where the title holds the text, case and accents ignored as in [matches],
     * as indices of [label]; null with no text or when the title does not hold it (a match by the code alone).
     */
    fun marked(
        label: String,
        query: String,
    ): IntRange? {
        val wanted = fold(query.trim())
        val folded = StringBuilder()
        val origin = mutableListOf<Int>()
        label.forEachIndexed { index, char ->
            val part = fold(char.toString())
            folded.append(part)
            repeat(part.length) { origin += index }
        }
        val at = if (wanted.isEmpty()) -1 else folded.indexOf(wanted)
        return if (at < 0) null else origin[at]..origin[at + wanted.length - 1]
    }

    /**
     * The language code [text] stands for (`sv`, `pt-BR` -> `pt`), or the problem: no 2-3 letters before any `-` or
     * `_`, or no platform name ([CodeProblem.NOT_A_CODE]); a language already in [roster] ([CodeProblem.ALREADY]).
     */
    fun codeOf(
        text: String,
        roster: List<String>,
        ui: Locale,
    ): Pair<String?, CodeProblem?> {
        val code = FillerTables.languageOf(text.trim())
        return when {
            code == null || entryOf(code, ui) == null -> null to CodeProblem.NOT_A_CODE
            code in roster -> null to CodeProblem.ALREADY
            else -> code to null
        }
    }

    private fun fold(text: String): String =
        accents.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

    private fun capital(
        text: String,
        locale: Locale,
    ): String = text.replaceFirstChar { it.titlecase(locale) }
}
