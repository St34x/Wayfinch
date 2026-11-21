// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.379b round 2: the numbers of the banner, snackbar and dialog recipes (`10-phone-screens.md` section 2, 7.1). */
class KitBannerRecipeTest {
    @Test
    fun `AC-06 a row banner is at least 72 dp, an action banner at least 164 dp`() {
        assertEquals(72, KitGeometry.rowMinHeightDp(hasSummary = true))
        assertEquals(164, KitGeometry.ACTION_BANNER_MIN_DP)
    }

    @Test
    fun `AC-06 a banner is a card of radius 12 with a 24 dp icon and 4 dp between title and body`() {
        assertEquals(12, KitGeometry.BANNER_RADIUS_DP)
        assertEquals(24, KitGeometry.BANNER_ICON_DP)
        assertEquals(4, KitGeometry.TEXT_GAP_DP)
    }

    @Test
    fun `a sheet is edge to edge, padded 24, radius 12, 24 above its actions, at the modal sheet elevation`() {
        assertEquals(24, KitGeometry.SHEET_PADDING_DP)
        assertEquals(12, KitGeometry.SHEET_RADIUS_DP)
        assertEquals(1, KitGeometry.SHEET_ELEVATION_DP)
        assertEquals(24, KitGeometry.SHEET_TO_ACTIONS_DP)
    }

    @Test
    fun `a sheet action is a nested button, the confirm filled or destructive and the other outlined`() {
        val filled = sheetAction(KitAction(KitButtonSpec("Continue", KitButtonStyle.TEXT)) {}, true, safe = false)
        assertEquals(KitButtonStyle.FILLED, filled.spec.style)
        assertTrue(filled.spec.inContainer)
        val destructive =
            sheetAction(KitAction(KitButtonSpec("Forget", KitButtonStyle.DESTRUCTIVE)) {}, confirm = true, safe = false)
        assertEquals(KitButtonStyle.DESTRUCTIVE, destructive.spec.style)
        assertEquals("Forget", destructive.spec.label)
        val other = sheetAction(KitAction(KitButtonSpec("Back", KitButtonStyle.TEXT)) {}, confirm = false, safe = false)
        assertEquals(KitButtonStyle.OUTLINED, other.spec.style)
    }

    @Test
    fun `AC-08 a snackbar stays 6 seconds and is at least 48 dp high`() {
        assertEquals(6_000, KitGeometry.SNACKBAR_MS)
        assertEquals(48, KitGeometry.SNACKBAR_MIN_DP)
    }
}
