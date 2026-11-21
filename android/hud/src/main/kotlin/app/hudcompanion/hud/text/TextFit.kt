// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

/**
 * Width in px of [text] as the glasses draw it; a glyph outside the table counts as `?` (what [sanitize] makes of
 * it).
 */
public fun textWidth(text: String): Int {
    var total = 0
    text.codePoints().forEach { total += GlyphWidths.widthOrUnknown(it) }
    return total
}

/**
 * One row for a box [widthPx] wide (a box's inner width: 4 px padding each side is already taken off): the sanitized
 * text on one line, cut with `…` when it is wider. The result is never wider than [widthPx] and never empty.
 */
public fun fit(
    text: String,
    widthPx: Int,
): String {
    requireWidth(widthPx)
    val row = oneLine(sanitize(text))
    return if (textWidth(row) <= widthPx) row else cutWithEllipsis(row, widthPx)
}

/**
 * The sanitized text broken into at most [lines] rows, each at most [widthPx] wide: at spaces, at a line break, and
 * inside a word wider than a row. Text that does not fit in [lines] rows ends its last row with `…`. An empty line is
 * [GlyphWidths.EMPTY_LINE]; the result is never empty.
 */
public fun wrap(
    text: String,
    widthPx: Int,
    lines: Int,
): List<String> {
    requireWidth(widthPx)
    require(lines >= 1) { "lines must be at least 1, was $lines" }
    val body = sanitize(text).trimEnd { it == '\n' || it == ' ' || it == GlyphWidths.EMPTY_LINE[0] }
    val rows = ArrayList<String>()
    var start = 0
    while (start < body.length) {
        if (rows.size == lines - 1) {
            rows += lastRow(body.substring(start), widthPx)
            break
        }
        val (row, next) = breakRow(body, start, widthPx)
        rows += row
        start = next
    }
    return rows.ifEmpty { listOf(GlyphWidths.EMPTY_LINE) }
}

private fun requireWidth(widthPx: Int) =
    require(widthPx >= GlyphWidths.MAX_PX) { "a box must be at least ${GlyphWidths.MAX_PX} px wide, was $widthPx" }

private fun oneLine(sanitized: String): String =
    sanitized
        .split('\n')
        .filter { it != GlyphWidths.EMPTY_LINE }
        .joinToString(" ")
        .ifEmpty { GlyphWidths.EMPTY_LINE }

// The longest prefix that leaves room for `…`, then `…`; the caller has checked widthPx against the ellipsis.
private fun cutWithEllipsis(
    row: String,
    widthPx: Int,
): String {
    val budget = widthPx - textWidth(GlyphWidths.ELLIPSIS)
    var used = 0
    var end = 0
    while (end < row.length) {
        val cp = row.codePointAt(end)
        used += GlyphWidths.widthOrUnknown(cp)
        if (used > budget) break
        end += Character.charCount(cp)
    }
    return row.substring(0, end).trimEnd() + GlyphWidths.ELLIPSIS
}

// The last allowed row: what is left, as it is when it fits one row, else cut with `…`.
private fun lastRow(
    rest: String,
    widthPx: Int,
): String {
    val row = oneLine(rest)
    val single = '\n' !in rest && textWidth(row) <= widthPx
    return if (single) row.trimEnd().ifEmpty { GlyphWidths.EMPTY_LINE } else cutWithEllipsis(row, widthPx)
}
