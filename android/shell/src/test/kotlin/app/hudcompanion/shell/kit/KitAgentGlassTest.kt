// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The open agent strip's glass pill (row P-CH, the operator's word of 2026-11-23: the name fill touched the glass's
 * edges): the 32 dp name fill keeps a 4 dp gap on every side, the 48 dp band around the glass stays. Numbers only,
 * from the token constants; the drawn gap is measured on the emulator (`AgentChipLoopInstrumentedTest`).
 */
class KitAgentGlassTest {
    private val fill = KitGeometry.AGENT_PILL_DP
    private val glass = KitGeometry.AGENT_GLASS_DP
    private val band = Size.Phone.TOUCH_MIN_DP

    @Test
    fun `the glass pill is the fill plus 4 dp on each side`() {
        assertEquals(32, fill, "the name fill keeps its 32 dp")
        assertEquals(40, glass, "32 + 2 x Space.XS")
        assertEquals(Space.Phone.XS_DP, KitGeometry.AGENT_FILL_GAP_DP)
        assertEquals(4, KitGeometry.AGENT_FILL_GAP_DP)
        assertEquals(4, (glass - fill) / 2, "the fill's gap above and below")
        assertEquals(0, (glass - fill) % 2, "the same gap on both sides, no odd dp")
    }

    @Test
    fun `the glass pill sits inside the 48 dp band with the same gap above and below`() {
        assertEquals(48, band, "the band around the glass stays 48 dp")
        assertTrue(glass < band, "the glass fits the band")
        assertEquals(4, (band - glass) / 2, "band to glass")
        assertEquals(8, (band - fill) / 2, "band to fill: glass gap 4 + fill gap 4")
    }
}
