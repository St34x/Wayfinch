// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

/**
 * The chat composer's height rule (the composer-expand UX spec, sections 3, 4 and 6; operator 2026-11-22 13:13): the
 * text region stops growing at [capDp] and scrolls inside; the expand glyph shows only while the text is taller than
 * that ([glyphShows]). Pure numbers in dp, so the cap is one JVM-tested function that [KitField] and its owner share
 * (RU-3); nothing here is a limit of the UI code: the two settings arrive as arguments (R16).
 */
public object ComposerCap {
    /** The text region never holds fewer lines than this (a layout identity of spec DD-3, not a setting). */
    public const val FLOOR_LINES: Int = 3

    /** One text line of the message field, in dp (`body_line`, 24); it is 48 dp at a font scale of 200 %. */
    public const val LINE_DP: Int = KitGeometry.EMPTY_BODY_LINE_SP

    /** The text's top and bottom padding together: a 56 dp field is one 24 dp line plus this (`lines x 24 + 32`). */
    public const val VERTICAL_DP: Int = KitGeometry.FIELD_MIN_DP - LINE_DP

    /**
     * The least text region while the expand glyph shows: its 48 dp target, the 8 dp token gap, the 56 dp bottom row,
     * less the Send target's 4 dp inset inside that row (spec section 3, step 5): 108 dp.
     */
    public const val GLYPH_REGION_MIN_DP: Int =
        KitGeometry.BACK_BUTTON_DP + KitGeometry.BUTTON_GAP_DP + KitGeometry.FIELD_MIN_DP - KitGeometry.BACK_INSET_DP

    private const val PERCENT = 100

    /**
     * The most the text region may be high, in dp, or null when nothing caps it. [limits] holds the two settings:
     * first `ui.composer_max_lines` (0 = no line cap; 1 and 2 count as [FLOOR_LINES]), second
     * `ui.composer_max_share` (0 = no share rule), the percent of [roomDp], the space between the app bar and the
     * keyboard (or the bottom bar); [aboveDp] is the rest of the
     * composer block (agent chip band, pinned rows, the gap under the field); [lineDp] is one text line (24, 48 at a
     * font scale of 200 %). The lines are `floor(share room / line)`, never fewer than [FLOOR_LINES]; with the glyph
     * the region is at least [GLYPH_REGION_MIN_DP].
     */
    public fun capDp(
        limits: Pair<Int, Int>,
        roomDp: Int,
        aboveDp: Int,
        lineDp: Int,
    ): Int? {
        val (maxLines, sharePercent) = limits
        val byLines = if (maxLines > 0) maxOf(maxLines, FLOOR_LINES) else null
        val byShare =
            if (sharePercent > 0) {
                Math.floorDiv(roomDp * sharePercent / PERCENT - aboveDp - VERTICAL_DP, lineDp)
            } else {
                null
            }
        val lines = listOfNotNull(byLines, byShare).minOrNull() ?: return null
        return maxOf(maxOf(lines, FLOOR_LINES) * lineDp + VERTICAL_DP, GLYPH_REGION_MIN_DP)
    }

    /** Whether the expand glyph shows: [expandOn] and the text is taller than the cap ([capDp], null = no cap). */
    public fun glyphShows(
        expandOn: Boolean,
        textDp: Int,
        capDp: Int?,
    ): Boolean = expandOn && capDp != null && textDp > capDp
}
