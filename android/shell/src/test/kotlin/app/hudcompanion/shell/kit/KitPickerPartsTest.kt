// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Opacity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The kit parts the agent picker stands on, as data: the end button of the app bar, the locked switch, a row with no
 * state line, the row mark, and the robot glyph (checked by its shape rules only, never its cells, so that a redrawn
 * robot is a data edit of the glyph json and no code or test change).
 */
class KitPickerPartsTest {
    private val words = { on: Boolean -> if (on) "On" else "Off" }

    @Test
    fun `the title keeps its 16 dp end margin without an end button and gives it up to the button with one`() {
        assertEquals(KitGeometry.SCREEN_MARGIN_DP, KitGeometry.titleEndDp(hasAction = false))
        assertEquals(0, KitGeometry.titleEndDp(hasAction = true))
    }

    @Test
    fun `the end button is the back button turned round, 48 dp square, 4 dp from the edge`() {
        assertEquals(48, KitGeometry.BACK_BUTTON_DP)
        assertEquals(4, KitGeometry.BACK_INSET_DP)
    }

    @Test
    fun `a locked switch is drawn at the disabled 38 percent and an unlocked one at full opacity`() {
        assertEquals(Opacity.Phone.DISABLED_PERCENT / 100f, switchAlpha(locked = true))
        assertEquals(0.38f, switchAlpha(locked = true))
        assertEquals(1f, switchAlpha(locked = false))
    }

    @Test
    fun `a switch trailing is unlocked and shows its state words unless it says otherwise`() {
        val plain = RowTrailing.Switch()
        assertFalse(plain.locked)
        assertTrue(plain.stateWords)
        assertTrue(RowTrailing.Switch(locked = true).locked)
    }

    @Test
    fun `a switch row with no state words and no summary has no summary line, so it is a 56 dp row`() {
        val bare = RowContent("Dev", trailing = RowTrailing.Switch(stateWords = false))
        assertNull(bare.shownSummary(on = true, words = words))
        assertEquals(56, KitGeometry.rowMinHeightDp(bare.shownSummary(true, words) != null))
    }

    @Test
    fun `a switch row with no state words still shows its own summary and its own summary words`() {
        val own = RowContent("Dev", "does dev work", trailing = RowTrailing.Switch(stateWords = false))
        assertEquals("does dev work", own.shownSummary(on = false, words = words))
        val spoken = RowContent("Dev", trailing = RowTrailing.Switch(summaryFor = { "x" }, stateWords = false))
        assertNull(spoken.shownSummary(on = false, words = words))
    }

    @Test
    fun `the row mark covers its lead and never more than the text`() {
        assertEquals(3, markLength("New - about", 3))
        assertEquals(3, markLength("New", 9))
        assertEquals(0, markLength("New", -2))
        assertEquals(0, markLength("", 3))
    }

    @Test
    fun `the robot glyph is in the icon set as a 16 by 16 pixel glyph with an outline and a filled form`() {
        val shape = KitGlyph.ROBOT.shape
        assertEquals("robot", shape.name)
        assertEquals(16, shape.n)
        assertEquals(24, shape.boxDp)
        assertNotEquals(shape.rows(false), shape.rows(true))
        assertTrue(shape.rows(false).any { '#' in it }, "the outline form has ink")
        assertTrue(shape.rows(true).any { '#' in it }, "the filled form has ink")
        assertFalse(KitGlyph.ROBOT.mirrors, "a front view has no right-to-left form")
    }
}
