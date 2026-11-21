// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

/**
 * The code mask (`notifications.mask_codes`, default on): a run of 4 to 10 ASCII digits, with at most one space or dash
 * inside, becomes `••••`. A run that is part of a longer number with `.`, `,`, `:`, `/` or `-` between digits (a clock
 * time `12:30`, a date `2026-11-15` or `15.11.2026`, an amount with a decimal `1234.50`) and a run next to a currency
 * sign (`$1234`, `1234 €`) stay. Runs of 11 digits or more (phone numbers) stay. Pure.
 */
internal object CodeMask {
    private const val BULLETS = "••••"
    private const val MIN_DIGITS = 4
    private const val MAX_DIGITS = 10

    /** A digit run with one optional space or dash inside, not glued to a longer number by a separator. */
    private val RUN = Regex("""(?<!\d)(?<!\d[.,:/\-])\d+(?:[ \-]\d+)?(?!\d)(?![.,:/\-]\d)""")

    /** [text] with every code run masked, and the number of runs masked. */
    fun mask(text: String): Pair<String, Int> {
        var count = 0
        val out =
            RUN.replace(text) { m ->
                if (isCode(text, m)) {
                    count++
                    BULLETS
                } else {
                    m.value
                }
            }
        return out to count
    }

    private fun isCode(
        text: String,
        run: MatchResult,
    ): Boolean {
        val digits = run.value.count { it in '0'..'9' }
        return digits in MIN_DIGITS..MAX_DIGITS && !nearCurrency(text, run.range)
    }

    /** A currency sign right before or after the run, or one space away. */
    private fun nearCurrency(
        text: String,
        range: IntRange,
    ): Boolean {
        val before = text.getOrNull(range.first - 1).let { if (it == ' ') text.getOrNull(range.first - 2) else it }
        val after = text.getOrNull(range.last + 1).let { if (it == ' ') text.getOrNull(range.last + 2) else it }
        return listOfNotNull(before, after).any { Character.getType(it) == Character.CURRENCY_SYMBOL.toInt() }
    }
}
