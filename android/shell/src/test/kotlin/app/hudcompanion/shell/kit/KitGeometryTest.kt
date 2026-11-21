// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The numbers the kit draws (T1.379a, `10-phone-screens.md` section 2) are the spec's, read from the token constants:
 * a token that moves, or an alias that points elsewhere, turns one of these red before any screen is measured.
 */
class KitGeometryTest {
    @Test
    fun `app bar 64, card padding 16 and radius 12, screen margin 16`() {
        assertEquals(64, KitGeometry.APP_BAR_DP)
        assertEquals(16, KitGeometry.CARD_PADDING_DP)
        assertEquals(12, KitGeometry.CARD_RADIUS_DP)
        assertEquals(16, KitGeometry.SCREEN_MARGIN_DP)
    }

    @Test
    fun `the bottom bar is 64 dp (PS-20)`() {
        assertEquals(64, KitGeometry.BOTTOM_BAR_DP)
    }

    @Test
    fun `a Home tile in a half row is the Brightness-tile size - 89 at 412, 76 at 360 (PS-21, spec 10 section 7-2)`() {
        assertEquals(89, KitGeometry.tileMinHeightPx(186, 8))
        assertEquals(76, KitGeometry.tileMinHeightPx(160, 8))
        assertEquals(48, KitGeometry.TILE_FULL_MIN_DP)
    }

    @Test
    fun `the glasses tile and every plugin tile share one block - 12 start, 8 above and below, 4 under the glyph`() {
        assertEquals(12, KitGeometry.TILE_SIDE_DP)
        assertEquals(8, KitGeometry.TILE_VERTICAL_DP)
        assertEquals(4, KitGeometry.TILE_TEXT_GAP_DP)
    }

    @Test
    fun `Home is one column from font 150 percent or a half column under 156 dp - 412 and 360 keep two`() {
        assertFalse(KitGeometry.oneColumn(380, 100), "412 dp: 186 dp columns")
        assertFalse(KitGeometry.oneColumn(328, 130), "360 dp at 130 %: 160 dp columns")
        assertFalse(KitGeometry.oneColumn(320, 100), "a 156 dp column is wide enough")
        assertTrue(KitGeometry.oneColumn(319, 100), "155 dp columns")
        assertTrue(KitGeometry.oneColumn(288, 100), "320 dp: 140 dp columns")
        assertTrue(KitGeometry.oneColumn(380, 150), "font 150 %")
        assertFalse(KitGeometry.oneColumn(380, 149))
        assertEquals(156, KitGeometry.COLUMN_MIN_DP)
    }

    @Test
    fun `the glasses tile keeps the split while width and height fit, else it flows`() {
        assertTrue(KitGeometry.tileSplitFits(162, 162, 73, 73), "exactly fits")
        assertFalse(KitGeometry.tileSplitFits(162, 163, 40, 73), "one px too wide")
        assertFalse(KitGeometry.tileSplitFits(162, 120, 74, 73), "one px too high for the half row")
        assertTrue(KitGeometry.tileSplitFits(304, 120, 200, Int.MAX_VALUE), "one column: the tile grows")
    }

    @Test
    fun `the battery items flow in one line 12 apart and wrap, never dropped`() {
        assertEquals(listOf(0, 0, 0), KitGeometry.flowRows(listOf(40, 40, 40), 12, 144))
        assertEquals(listOf(0, 0, 1), KitGeometry.flowRows(listOf(40, 40, 40), 12, 143))
        assertEquals(listOf(0, 1, 2), KitGeometry.flowRows(listOf(60, 60, 60), 12, 100))
        assertEquals(listOf(0, 1), KitGeometry.flowRows(listOf(200, 10), 12, 100), "a too-wide item keeps its row")
        assertEquals(emptyList<Int>(), KitGeometry.flowRows(emptyList(), 12, 100))
    }

    @Test
    fun `a row is 56 dp, 72 dp with a summary`() {
        assertEquals(56, KitGeometry.rowMinHeightDp(hasSummary = false))
        assertEquals(72, KitGeometry.rowMinHeightDp(hasSummary = true))
        assertEquals(72, Component.ListRow.MIN_HEIGHT_TWO_LINES_DP)
    }

    @Test
    fun `the switch is a 52 x 32 track with a 24 dp thumb on and a 16 dp thumb off`() {
        assertEquals(52, KitGeometry.SWITCH_TRACK_W_DP)
        assertEquals(32, KitGeometry.SWITCH_TRACK_H_DP)
        assertEquals(24, KitGeometry.SWITCH_THUMB_ON_DP)
        assertEquals(16, KitGeometry.SWITCH_THUMB_OFF_DP)
    }

    @Test
    fun `the back button is a 48 dp target 4 dp from the edge and gaps are 8, 16 and 24`() {
        assertEquals(48, KitGeometry.BACK_BUTTON_DP)
        assertEquals(4, KitGeometry.BACK_INSET_DP)
        assertEquals(16, KitGeometry.BETWEEN_GROUPS_DP)
        assertEquals(24, KitGeometry.SECTION_ABOVE_DP)
        assertEquals(8, KitGeometry.SECTION_BELOW_DP)
        assertEquals(8, KitGeometry.ICON_GAP_DP)
        assertEquals(40, KitGeometry.ICON_DP + KitGeometry.TEXT_START_GAP_DP) // text at x 72 = 32 + 40
    }

    @Test
    fun `the bar is flat at rest and raised once content is under it`() {
        assertFalse(KitGeometry.barRaised(0))
        assertTrue(KitGeometry.barRaised(1))
    }

    /** Operator 2026-11-15: a plugin tile is half the width and tall like the glasses tile, never full width. */
    @Test
    fun `a Home tile at 412 dp is half the width and tall - 186 x 89, two per row, never full width`() {
        val contentDp = 412 - 2 * KitGeometry.SCREEN_MARGIN_DP
        val gap = KitGeometry.BUTTON_GAP_DP
        val width = (contentDp - (KitGeometry.HOME_COLUMNS - 1) * gap) / KitGeometry.HOME_COLUMNS
        val height = KitGeometry.tileMinHeightPx(width, gap)
        assertEquals(2, KitGeometry.HOME_COLUMNS)
        assertEquals(186, width)
        assertEquals(89, height)
        assertEquals(contentDp, 2 * width + gap, "two tiles and the gap fill the row")
        assertTrue(width * 2 < contentDp, "a tile is under half of the row")
        val ratio = height.toDouble() / width
        assertTrue(ratio in 0.45..0.5, "height / width = $ratio: tall, as the Brightness tile")
    }

    @Test
    fun `a Home tile at 360 dp is 160 x 76 - the same ratio`() {
        val contentDp = 360 - 2 * KitGeometry.SCREEN_MARGIN_DP
        val gap = KitGeometry.BUTTON_GAP_DP
        val width = (contentDp - (KitGeometry.HOME_COLUMNS - 1) * gap) / KitGeometry.HOME_COLUMNS
        assertEquals(160, width)
        assertEquals(76, KitGeometry.tileMinHeightPx(width, gap))
    }
}
