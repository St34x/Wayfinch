// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

/**
 * One row cut off the front of [text] from [start]: its text and the index where the next row starts.
 * Breaks at a line break, else at the last space that lets the row fit, else inside the word.
 */
internal fun breakRow(
    text: String,
    start: Int,
    widthPx: Int,
): Pair<String, Int> {
    var used = 0
    var lastSpace = -1
    var i = start
    var row: Pair<String, Int>? = null
    while (row == null && i < text.length) {
        val cp = text.codePointAt(i)
        used += GlyphWidths.widthOrUnknown(cp)
        row =
            when {
                cp == '\n'.code -> rowOf(text, start, i, i + 1)
                used > widthPx -> overflowRow(text, start, i, lastSpace)
                else -> null
            }
        if (cp == ' '.code) lastSpace = i
        i += Character.charCount(cp)
    }
    return row ?: rowOf(text, start, text.length, text.length)
}

// The code point at [at] does not fit: a space ends the row, else the row ends at the last space, else inside the word.
private fun overflowRow(
    text: String,
    start: Int,
    at: Int,
    lastSpace: Int,
): Pair<String, Int> =
    when {
        text[at] == ' ' -> rowOf(text, start, at, skipSpaces(text, at))
        lastSpace > start -> rowOf(text, start, lastSpace, skipSpaces(text, lastSpace))
        else -> rowOf(text, start, at, at)
    }

private fun skipSpaces(
    text: String,
    from: Int,
): Int {
    var i = from
    while (i < text.length && text[i] == ' ') i++
    return i
}

private fun rowOf(
    text: String,
    start: Int,
    end: Int,
    next: Int,
): Pair<String, Int> = text.substring(start, end).trimEnd().ifEmpty { GlyphWidths.EMPTY_LINE } to next
