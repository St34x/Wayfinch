// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.413b, the row geometry of `10-phone-screens.md` 7.2 (UX-APP-124) at 412 / 360 dp and font 100 / 110 / 130 / 200 %.
 * The plan works in pixels with the measured text widths; here density is 1 (px = dp) and the widths and line heights
 * grow with the font like the mockup fonts ("100 %" at 22 sp ~ 56 dp, "Position" at 14 sp ~ 54 dp). The real font is
 * measured on the device (`QuickRowInstrumentedTest`).
 */
class QuickRowGeometryTest {
    private fun measures(
        font: Int,
        label: Int = LABEL_DP,
    ) = QuickRowMeasures(
        gapPx = 8,
        insetPx = 12,
        sidesPx = 16,
        iconPx = 24,
        columnMinPx = 156,
        valueWidthPx = VALUE_DP * font / 100,
        labelWidthPx = label * font / 100,
        titleLinePx = 28 * font / 100,
        labelLinePx = 20 * font / 100,
        innerGapPx = 4,
    )

    private fun plan(
        window: Int,
        font: Int,
    ) = planQuickRow(window - 2 * 16, font, measures(font))

    @Test
    fun `412 at font 100 is one row - 186 x 89 and two 89 x 89 tiles`() {
        val plan = plan(412, 100)
        assertFalse(plan.oneColumn)
        assertEquals(186, plan.columnPx)
        assertEquals(89, plan.smallPx)
        assertEquals(89, plan.heightPx)
    }

    @Test
    fun `360 at font 100 is one row - 160 x 76 and two 76 x 76 tiles`() {
        val plan = plan(360, 100)
        assertFalse(plan.oneColumn)
        assertEquals(160, plan.columnPx)
        assertEquals(76, plan.smallPx)
        assertEquals(76, plan.heightPx)
    }

    @Test
    fun `the small tiles and the gap fill the end column exactly`() {
        for (window in listOf(412, 360)) {
            val plan = plan(window, 100)
            assertEquals(plan.columnPx, 2 * plan.smallPx + 8, "$window")
            assertEquals(window - 32, 2 * plan.columnPx + 8, "$window")
        }
    }

    @Test
    fun `font 110 and 130 keep 412 as one row, 360 keeps it at 110 and falls to one column at 130`() {
        assertFalse(plan(412, 110).oneColumn)
        assertFalse(plan(412, 130).oneColumn)
        assertFalse(plan(360, 110).oneColumn)
        assertTrue(plan(360, 130).oneColumn, "Position needs 70 of 60 dp")
    }

    @Test
    fun `font 200 is one column at 412 and at 360, from font 150 on whatever fits`() {
        assertTrue(plan(412, 200).oneColumn)
        assertTrue(plan(360, 200).oneColumn)
        assertTrue(planQuickRow(412 - 32, 150, measures(100)).oneColumn, "150 % stacks although every text fits")
        assertFalse(planQuickRow(412 - 32, 149, measures(100)).oneColumn)
    }

    @Test
    fun `a column under 156 dp is one column at font 100`() {
        assertFalse(plan(360, 100).oneColumn, "160 dp")
        assertTrue(plan(320, 100).oneColumn, "(288 - 8) / 2 = 140 dp")
    }

    @Test
    fun `a text that does not fit one line in its tile makes one column`() {
        assertTrue(planQuickRow(380, 100, measures(100, label = 74)).oneColumn, "74 > 89 - 16")
        assertFalse(planQuickRow(380, 100, measures(100, label = 73)).oneColumn, "73 = 89 - 16")
        val wide = measures(100).copy(valueWidthPx = 186 - 2 * 12 - 24 - 8 + 1)
        assertTrue(planQuickRow(380, 100, wide).oneColumn, "the value does not fit beside the sun")
    }

    @Test
    fun `the row grows with its content - the tallest of the half row, the slider and the small tile`() {
        val tall = measures(100).copy(labelLinePx = 40, titleLinePx = 28)
        assertEquals(12 + 24 + 4 + 40 + 12, planQuickRow(380, 100, tall).heightPx, "a small tile")
        val title = measures(100).copy(titleLinePx = 70)
        assertEquals(12 + 70 + 12, planQuickRow(380, 100, title).heightPx, "the slider")
        assertEquals(89, planQuickRow(380, 100, measures(100)).heightPx, "the half row")
    }

    private companion object {
        const val VALUE_DP = 56
        const val LABEL_DP = 54
    }
}
