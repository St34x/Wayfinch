// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Color.Phone
import app.hudcompanion.uitokens.generated.Color.PhoneDark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T1.413 section 7.2: the small quick tile's look and the slider's round-6 colours. */
class KitQuickTileLookTest {
    @Test
    fun `a switch that is on inverts to accent with on_accent content and no edge`() {
        val look = quickTileLook(KitQuickTileKind.SWITCH, on = true, night = false)
        assertEquals(QuickTileLook(Phone.ACCENT.toInt(), Phone.ON_ACCENT.toInt(), 0), look)
        val dark = quickTileLook(KitQuickTileKind.SWITCH, on = true, night = true)
        assertEquals(QuickTileLook(PhoneDark.ACCENT.toInt(), PhoneDark.ON_ACCENT.toInt(), 0), dark)
    }

    @Test
    fun `an off switch and a button are cards with a hairline`() {
        val card = QuickTileLook(Phone.SURFACE.toInt(), Phone.ON_SURFACE.toInt(), Phone.OUTLINE_VARIANT.toInt())
        assertEquals(card, quickTileLook(KitQuickTileKind.SWITCH, on = false, night = false))
        assertEquals(card, quickTileLook(KitQuickTileKind.BUTTON, on = false, night = false))
        assertEquals(card, quickTileLook(KitQuickTileKind.BUTTON, on = true, night = false))
        val dark =
            QuickTileLook(PhoneDark.SURFACE.toInt(), PhoneDark.ON_SURFACE.toInt(), PhoneDark.OUTLINE_VARIANT.toInt())
        assertEquals(dark, quickTileLook(KitQuickTileKind.SWITCH, on = false, night = true))
    }

    @Test
    fun `the slider track is surface_well and the fill slider_fill, light and dark`() {
        assertEquals(Phone.SURFACE_WELL.toInt(), SliderColours.track(night = false))
        assertEquals(PhoneDark.SURFACE_WELL.toInt(), SliderColours.track(night = true))
        assertEquals(Phone.SLIDER_FILL.toInt(), SliderColours.fill(night = false))
        assertEquals(PhoneDark.SLIDER_FILL.toInt(), SliderColours.fill(night = true))
    }
}
