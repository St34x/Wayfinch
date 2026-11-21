// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The one switch of the kit: its size is the `component.switch` tokens and the thumb rides from end to end. */
class KitSwitchGeometryTest {
    private val w = KitGeometry.SWITCH_TRACK_W_DP.toFloat()
    private val h = KitGeometry.SWITCH_TRACK_H_DP.toFloat()

    @Test
    fun `the switch has one size, read from the component switch tokens`() {
        assertEquals(Component.Switch.TRACK_W_DP, KitGeometry.SWITCH_TRACK_W_DP)
        assertEquals(Component.Switch.TRACK_H_DP, KitGeometry.SWITCH_TRACK_H_DP)
        assertEquals(Component.Switch.THUMB_ON_DP, KitGeometry.SWITCH_THUMB_ON_DP)
        assertEquals(Component.Switch.THUMB_OFF_DP, KitGeometry.SWITCH_THUMB_OFF_DP)
    }

    @Test
    fun `an on thumb is one radius in from the end and an off thumb one in from the start`() {
        assertEquals(36f, KitGeometry.switchThumbCenterX(w, h, on = true, rtl = false))
        assertEquals(16f, KitGeometry.switchThumbCenterX(w, h, on = false, rtl = false))
    }

    @Test
    fun `right to left mirrors the thumb and nothing else`() {
        assertEquals(16f, KitGeometry.switchThumbCenterX(w, h, on = true, rtl = true))
        assertEquals(36f, KitGeometry.switchThumbCenterX(w, h, on = false, rtl = true))
    }

    @Test
    fun `the thumb stays inside the track in every state, direction and scale`() {
        val cases = listOf(1f, 2.625f, 3f).flatMap { scale -> listOf(true, false).map { on -> scale to on } }
        for ((scale, on) in cases) {
            val thumbDp = if (on) KitGeometry.SWITCH_THUMB_ON_DP else KitGeometry.SWITCH_THUMB_OFF_DP
            for (rtl in listOf(true, false)) {
                val cx = KitGeometry.switchThumbCenterX(w * scale, h * scale, on, rtl)
                val radius = thumbDp * scale / 2
                assertTrue(cx - radius >= 0f && cx + radius <= w * scale, "on=$on rtl=$rtl scale=$scale")
            }
        }
    }

    @Test
    fun `a thumb never outgrows the track and the on thumb is the bigger`() {
        assertTrue(KitGeometry.SWITCH_THUMB_OFF_DP < KitGeometry.SWITCH_THUMB_ON_DP)
        assertTrue(KitGeometry.SWITCH_THUMB_ON_DP < KitGeometry.SWITCH_TRACK_H_DP)
    }

    @Test
    fun `the host of the switch, a one or two line row, is at least the 48 dp touch target`() {
        assertTrue(KitGeometry.rowMinHeightDp(hasSummary = false) >= Size.TOUCH_MIN_DP)
        assertTrue(KitGeometry.rowMinHeightDp(hasSummary = true) >= Size.TOUCH_MIN_DP)
        assertEquals(48, Size.TOUCH_MIN_DP)
    }
}
