// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The settings section builder, by the numbers of the design (settings sub-pages 3.1, 3.2). */
class SettingsSectionTest {
    @Test
    fun `a section needs at least one row`() {
        assertThrows(IllegalArgumentException::class.java) { SettingsSection(rows = emptyList()) }
    }

    @Test
    fun `a header sits 24 dp above its card and 8 below, a footer 8 below the card, the first block 16 below`() {
        assertEquals(24, KitGeometry.SECTION_ABOVE_DP)
        assertEquals(8, KitGeometry.SECTION_BELOW_DP)
        assertEquals(16, KitGeometry.BETWEEN_GROUPS_DP)
    }

    @Test
    fun `header and footer text start at x 32, the card edge plus the card padding`() {
        assertEquals(32, KitGeometry.SCREEN_MARGIN_DP + KitGeometry.CARD_PADDING_DP)
    }

    @Test
    fun `a settings row is 56 dp high, 72 dp with a summary, as every row`() {
        assertEquals(56, KitGeometry.rowMinHeightDp(false))
        assertEquals(72, KitGeometry.rowMinHeightDp(true))
    }
}
