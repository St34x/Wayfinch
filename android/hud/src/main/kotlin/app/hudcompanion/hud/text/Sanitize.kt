// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

import java.text.Normalizer

// Emoji_Presentation code points (Unicode emoji-data) plus the selectors that decorate them. HUD glyph rule:
// emoji are removed; every other character outside the width table becomes `?` (the firmware would drop it silently
// and break the wrapping). Text-style symbols such as the check mark, the warning sign or a heart stay `?`.
@Suppress("MagicNumber") // the numbers are the data of the table
private val emojiRanges: List<IntRange> =
    listOf(
        0x1F000..0x1FAFF,
        0xFE00..0xFE0F,
        0x20E3..0x20E3,
        0x231A..0x231B,
        0x23E9..0x23F3,
        0x2614..0x2615,
        0x2648..0x2653,
        0x267F..0x267F,
        0x2693..0x2693,
        0x26A1..0x26A1,
        0x26AA..0x26AB,
        0x26BD..0x26BE,
        0x26C4..0x26C5,
        0x26CE..0x26CE,
        0x26D4..0x26D4,
        0x26EA..0x26EA,
        0x26F2..0x26F5,
        0x26FA..0x26FA,
        0x26FD..0x26FD,
        0x2705..0x2705,
        0x270A..0x270B,
        0x2728..0x2728,
        0x274C..0x274C,
        0x274E..0x274E,
        0x2753..0x2755,
        0x2757..0x2757,
        0x2795..0x2797,
        0x27B0..0x27B0,
        0x27BF..0x27BF,
        0x2B1B..0x2B1C,
        0x2B50..0x2B50,
        0x2B55..0x2B55,
    )

// Typographic characters the firmware set lacks, and the ASCII stand-in the ADR names (section 5 fallbacks).
private val replacements: Map<Int, String> =
    mapOf(
        '\u00A0'.code to " ",
        '\t'.code to " ",
        '\u2018'.code to "'",
        '\u2019'.code to "'",
        '\u201C'.code to "\"",
        '\u201D'.code to "\"",
        '\u00AB'.code to "\"",
        '\u00BB'.code to "\"",
        '\u2013'.code to "-",
        '\u2014'.code to "-",
    )

private fun isRemoved(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.CONTROL.toInt() ||
        type == Character.FORMAT.toInt() ||
        emojiRanges.any { codePoint in it }
}

private fun StringBuilder.appendSanitized(codePoint: Int) {
    when {
        codePoint == '\n'.code -> append('\n')
        replacements.containsKey(codePoint) -> append(replacements.getValue(codePoint))
        isRemoved(codePoint) -> Unit
        GlyphWidths.of(codePoint) != null -> appendCodePoint(codePoint)
        else -> append('?')
    }
}

/**
 * The text the glasses can draw: NFC, line breaks as `\n`, controls, bidi marks, zero-width characters and emoji
 * removed, curly quotes, guillemets and dashes replaced by ASCII, any other character outside the width table `?`.
 * An empty line (and an empty result) is the one zero-width glyph [GlyphWidths.EMPTY_LINE], never nothing.
 */
public fun sanitize(text: String): String {
    val normal = Normalizer.normalize(text, Normalizer.Form.NFC).replace("\r\n", "\n").replace('\r', '\n')
    val out = StringBuilder(normal.length)
    normal.codePoints().forEach { out.appendSanitized(it) }
    return out.split('\n').joinToString("\n") { it.ifEmpty { GlyphWidths.EMPTY_LINE } }
}
