// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.shell.kit.MirrorZone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt
import app.hudcompanion.uitokens.generated.Color as TokenColour

/**
 * T1.263b, the Home mirror zone (round 2, operator 2026-11-09 evening): the zone is one step darker than the page in
 * both themes (the glasses screen has no frame, operator 2026-11-15), and every ink of the
 * four mirror looks - green, grey, grey in the case, glasses glyph - reads 3:1 or more on the zone in
 * the dark and the light theme, at every brightness level. The expected token table is written out here; the device
 * run measures the same on the drawn screen.
 */
class PreviewContrastTest {
    private val dark =
        PreviewColours(
            TokenColour.PhoneDark.SURFACE_WELL.toInt(),
            TokenColour.Hud.FG.toInt(),
            TokenColour.PhoneDark.OUTLINE.toInt(),
        )
    private val light =
        PreviewColours(
            TokenColour.Phone.SURFACE_VARIANT.toInt(),
            TokenColour.Hud.DIM.toInt(),
            TokenColour.Phone.MUTED.toInt(),
        )
    private val themes = mapOf("dark" to dark, "light" to light)

    /** The ink of each look at [level]: green (display active), grey (off or UNKNOWN), and the no-page glyph. */
    private fun inks(
        colours: PreviewColours,
        level: Int,
    ): Map<String, Int> {
        val looks =
            mapOf(
                "green" to mirrorLook(MirrorPanel.LIVE, true, level),
                "grey" to mirrorLook(MirrorPanel.LIVE, false, level),
                "grey in case" to mirrorLook(MirrorPanel.IN_CASE, false, level),
            ).mapValues { (_, look) -> checkNotNull(look).let { PreviewInk.of(colours, it.gain, it.displayOn).lit } }
        return looks + ("glyph" to colours.off)
    }

    @Test
    fun `the colours the screen draws are the written-out token table`() {
        assertEquals(dark, PreviewColours.of(night = true))
        assertEquals(light, PreviewColours.of(night = false))
    }

    @Test
    fun `the ratio is WCAG 2 - 21 for black on white, 1 for the same colour`() {
        assertEquals(21.0, PreviewContrast.ratio(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 1e-9)
        assertEquals(1.0, PreviewContrast.ratio(dark.page, dark.page), 1e-9)
        assertEquals(12.29, PreviewContrast.ratio(dark.ink, dark.page), 0.01, "HUD green on the dark zone")
    }

    @Test
    fun `the zone is a step darker than the page, dark and light`() {
        val pages = mapOf(true to TokenColour.PhoneDark.BACKGROUND, false to TokenColour.Phone.BACKGROUND)
        pages.forEach { (night, page) ->
            val zone = MirrorZone.fill(night)
            val step = PreviewContrast.ratio(zone, page.toInt())
            assertTrue(luminance(zone) < luminance(page.toInt()), "night=$night: the zone is darker than the page")
            assertTrue(step > 1.0 && step < ZONE_STEP_MAX, "night=$night: a LITTLE darker, $step:1")
            println("T1263B2 night=$night zone on page ${"%.2f".format(step)}")
        }
    }

    @Test
    fun `every state's ink reads 3 to 1 on the zone, dark and light, at every brightness level`() {
        themes.forEach { (theme, colours) ->
            (1..100).forEach { level ->
                inks(colours, level).forEach { (state, ink) ->
                    val ratio = PreviewContrast.ratio(ink, colours.page)
                    assertTrue(ratio >= PreviewContrast.MIN, "$theme $state level $level: $ratio:1")
                }
            }
            listOf(1, 50, 100).forEach { level ->
                val ratios = inks(colours, level).mapValues { (_, ink) -> PreviewContrast.ratio(ink, colours.page) }
                println("T1263B2 $theme level $level ${ratios.mapValues { "%.2f".format(it.value) }}")
            }
        }
    }

    @Test
    fun `the dark theme keeps its look from the default level up - the plain gain blend, no lift`() {
        (50..100).forEach { level ->
            val gain = PreviewPixels.gainFor(level)
            val plain = blend(gain, dark.ink, dark.page)
            assertEquals(plain, PreviewInk.of(dark, gain, true).lit, "dark level $level")
        }
    }

    @Test
    fun `control - the light outline grey as off ink and HUD green fail on the zone`() {
        val grey = PreviewContrast.ratio(TokenColour.Phone.OUTLINE.toInt(), light.page)
        assertTrue(grey < PreviewContrast.MIN, "the light outline grey on the light zone: $grey:1")
        val green = PreviewContrast.ratio(TokenColour.Hud.FG.toInt(), light.page)
        assertTrue(green < PreviewContrast.MIN, "HUD green on the light zone: $green:1")
    }

    /** A number that grows with the relative luminance of [colour] (its ratio against black). */
    private fun luminance(colour: Int): Double = PreviewContrast.ratio(colour, 0xFF000000.toInt())

    private fun blend(
        gain: Float,
        top: Int,
        bottom: Int,
    ): Int {
        val rgb =
            listOf(16, 8, 0).map { s ->
                (((top ushr s) and 0xFF) * gain + ((bottom ushr s) and 0xFF) * (1 - gain)).roundToInt() shl s
            }
        return rgb.fold(0xFF shl 24) { a, b -> a or b }
    }

    private companion object {
        /** The zone is only a little darker than the page: under 1.5:1. */
        const val ZONE_STEP_MAX = 1.5
    }
}
