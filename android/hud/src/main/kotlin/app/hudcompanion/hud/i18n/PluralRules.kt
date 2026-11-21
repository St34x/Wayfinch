// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import java.util.Locale
import kotlin.math.abs

/**
 * Plural rules of the languages the HUD can show, for whole numbers (CLDR cardinal rules; the HUD counts seconds,
 * tasks and similar integers only).
 *
 * Adding a language: add one row to `rows` (its categories and its selector), add the translated catalog
 * `i18n/values-<lang>/strings_hud.xml`, and extend `PluralRulesTest` with the boundary numbers of the new row. A
 * language without a row is never loaded: `HudCatalog.load` falls back to `en`.
 *
 * Deviation from CLDR: French `many` (multiples of 1,000,000) is not modelled; no HUD counter gets there.
 */
public object PluralRules {
    private const val DECIMAL = 10L
    private const val CENTURY = 100L
    private const val ELEVEN = 11L
    private const val FEW_FROM = 2L
    private const val FEW_TO = 4L
    private const val TEEN_FROM = 12L
    private const val TEEN_TO = 14L

    private class Row(
        val categories: Set<PluralCategory>,
        val select: (Long) -> PluralCategory,
    )

    private val oneOther = setOf(PluralCategory.ONE, PluralCategory.OTHER)
    private val slavic = setOf(PluralCategory.ONE, PluralCategory.FEW, PluralCategory.MANY, PluralCategory.OTHER)

    private val rows: Map<String, Row> =
        mapOf(
            "en" to Row(oneOther) { if (it == 1L) PluralCategory.ONE else PluralCategory.OTHER },
            "fr" to Row(oneOther) { if (it == 0L || it == 1L) PluralCategory.ONE else PluralCategory.OTHER },
            "ru" to Row(slavic, ::slavicCategory),
            "uk" to Row(slavic, ::slavicCategory),
        )

    // ru and uk: one (1, 21, 101, not 11), few (2-4, 22-24, not 12-14), many (the rest of the integers).
    private fun slavicCategory(n: Long): PluralCategory {
        val last = n % DECIMAL
        val lastTwo = n % CENTURY
        return when {
            last == 1L && lastTwo != ELEVEN -> PluralCategory.ONE
            last in FEW_FROM..FEW_TO && lastTwo !in TEEN_FROM..TEEN_TO -> PluralCategory.FEW
            else -> PluralCategory.MANY
        }
    }

    /** The language part of a BCP 47 tag (`ru-RU` -> `ru`), lower case. */
    public fun language(tag: String): String {
        val language = tag.substringBefore('-').substringBefore('_')
        return language.lowercase(Locale.ROOT)
    }

    /** Whether the language of [tag] has a rule row. */
    public fun supports(tag: String): Boolean = language(tag) in rows

    /** The categories a catalog of the language must give in every `<plurals>`; null when the language has no row. */
    public fun categories(tag: String): Set<PluralCategory>? = rows[language(tag)]?.categories

    /** The category of [n] (its absolute value) in the language of [tag]; null when the language has no row. */
    public fun select(
        tag: String,
        n: Int,
    ): PluralCategory? {
        val row = rows[language(tag)] ?: return null
        return row.select(abs(n.toLong()))
    }
}
