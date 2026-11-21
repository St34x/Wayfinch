// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

/**
 * Advance width in px of every glyph the HUD may show, for the G2 firmware font (one size, proportional).
 *
 * Source (the project's G2 display research, PRETEXT 0.1.4 and the Mentra G2 profile): space 6, hyphen 10,
 * Cyrillic `а`..`щ` 12..15, `Ж` 17, `і ї є ґ Ґ Ї` 4/6/12/10/12/8, symbols 20. Where the source gives only a class
 * average (Latin lower case 9.7, upper case 11.5, digits 11.3, Cyrillic lower case 11.8, wide capitals 16.8) the table
 * holds the average rounded UP, so a line is never measured shorter than it is drawn (UNVERIFIED on glass; S34 and a
 * per-glyph PRETEXT export replace these rows).
 * The table is data: only the rows below change.
 */
public object GlyphWidths {
    /** Width of the widest glyph (symbols, `…`): a box narrower than this cannot hold any glyph. */
    public const val MAX_PX: Int = 20

    /** Width of `?`, used for a glyph that is not in the table (sanitize turns such a glyph into `?`). */
    public const val UNKNOWN_PX: Int = 10

    /** U+200B: the one glyph of an empty line; it has no width. */
    public const val EMPTY_LINE: String = "\u200B"

    /** The cut mark of a row that does not fit (T1.255 card rule). */
    public const val ELLIPSIS: String = "…"

    private const val LATIN_LOWER = "abcdefghijklmnopqrstuvwxyzàâäçéèêëîïôöùûüÿ"
    private const val LATIN_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZÀÂÄÇÉÈÊËÎÏÔÖÙÛÜŸ"
    private const val DIGITS = "0123456789"
    private const val PUNCTUATION = ".,:;!?'\"()[]{}/\\+=*_<>|~^$#`"
    private const val CHROME = "…●○■□▲△▶▷▼▽◀◁←↑→↓━─│╭╮╯╰▏▍▁▂▃▄▅▆▇█"
    private const val CYRILLIC_LOWER = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
    private const val CYRILLIC_UPPER = "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯІЄ"

    // Later rows win over earlier ones. Each row: width in px, the characters it covers.
    @Suppress("MagicNumber") // the numbers are the data of the table
    private val rows: List<Pair<Int, String>> =
        listOf(
            0 to EMPTY_LINE,
            6 to " ",
            10 to LATIN_LOWER + "-" + PUNCTUATION,
            12 to LATIN_UPPER + DIGITS + "є" + "Ґ",
            15 to CYRILLIC_UPPER + "mwæœ",
            12 to CYRILLIC_LOWER,
            15 to "жмшщыю",
            17 to "MWÆŒЖМШЩЮ%&@",
            20 to CHROME,
            4 to "і",
            6 to "ї",
            10 to "ґ",
            8 to "Ї",
        )

    private val widths: Map<Int, Int> =
        buildMap {
            for ((px, chars) in rows) chars.codePoints().forEach { put(it, px) }
        }

    /** Width of the code point in px, or null when the glyph is not in the table. */
    public fun of(codePoint: Int): Int? = widths[codePoint]

    internal fun widthOrUnknown(codePoint: Int): Int = widths[codePoint] ?: UNKNOWN_PX
}
