// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import app.hudcompanion.uitokens.generated.Color as TokenColour

/**
 * T1.412 part s and GS-4, the mirror card view without Robolectric (as `GlassesPictureViewTest`): what each panel
 * paints ([mirrorLook]) from the colour rule of the copy to the ink colours (green at the brightness gain only while
 * the glasses display is active, grey and unscaled otherwise, in every panel), and the drop-in contract of
 * [MirrorCard] against the `GlassesPreview` placeholder it replaces (read from the sources).
 */
class MirrorCardTest {
    private val ink = TokenColour.Hud.FG.toInt()
    private val page = TokenColour.PhoneDark.SURFACE_WELL.toInt()
    private val grey = TokenColour.PhoneDark.OUTLINE.toInt()
    private val colours = PreviewColours(page, ink, grey)
    private val lightColours =
        PreviewColours(
            TokenColour.Phone.SURFACE_VARIANT.toInt(),
            TokenColour.Hud.DIM.toInt(),
            TokenColour.Phone.MUTED.toInt(),
        )
    private val shown = GlassesState.entries.filter { it != GlassesState.G0_NOT_PAIRED }

    private fun look(
        state: GlassesState,
        green: Boolean,
        level: Int = 60,
        paused: Boolean = false,
    ): MirrorLook {
        val facts = HomeFacts(LinkRowState.UP, null, state, BatteryPill.None)
        return checkNotNull(mirrorLook(mirrorCard(facts, paused).panel, green, level)) { "$state is hidden" }
    }

    private fun ch(
        colour: Int,
        shift: Int,
    ) = (colour ushr shift) and 0xFF

    private fun isGreen(colour: Int) = ch(colour, 8) > ch(colour, 16) && ch(colour, 8) > ch(colour, 0)

    @Test
    fun `green - the copy in green ink at the brightness gain in every shown panel, dark and light`() {
        shown.forEach { state ->
            listOf(false, true).forEach { paused ->
                val full = look(state, green = true, level = 100, paused = paused)
                assertTrue(full.displayOn, "$state: green reads on")
                assertEquals(1f, full.gain, 0.0001f)
                val low = look(state, green = true, level = 0, paused = paused)
                assertEquals(0.2f, low.gain, 0.0001f, "level 0 keeps the 0.2 floor")
                val inks = listOf(colours, lightColours).flatMap { theme -> listOf(full, low).map { theme to it } }
                inks.forEach { (theme, at) ->
                    assertTrue(isGreen(PreviewInk.of(theme, at.gain, at.displayOn).lit), "$state: green ink")
                }
            }
        }
    }

    @Test
    fun `grey - not green (off or UNKNOWN) is the off ink, unscaled, in every shown panel, at any level`() {
        shown.forEach { state ->
            listOf(0, 1, 60, 100).forEach { level ->
                val off = look(state, green = false, level = level)
                assertFalse(off.displayOn, "$state: grey reads off")
                assertEquals(1f, off.gain, "$state: an off display is never scaled")
                listOf(colours, lightColours).forEach { theme ->
                    assertEquals(theme.off, PreviewInk.of(theme, off.gain, off.displayOn).lit, "$state: the off ink")
                }
            }
        }
    }

    @Test
    fun `G0 hides the card whatever the colour rule says`() {
        val g0 = HomeFacts(LinkRowState.UP, null, GlassesState.G0_NOT_PAIRED, BatteryPill.None)
        assertNull(mirrorLook(mirrorCard(g0).panel, true, 60), "G0: the card is hidden")
        assertNull(mirrorLook(mirrorCard(g0).panel, false, 60), "G0: the card is hidden")
    }

    @Test
    fun `the in-case panel says so to TalkBack, green or not`() {
        listOf(GlassesState.G5C_IN_CASE, GlassesState.G5D_CHARGING_IN_CASE).forEach { state ->
            val facts = HomeFacts(LinkRowState.UP, null, state, BatteryPill.None)
            listOf(false, true).forEach { green ->
                assertEquals(R.string.app_home_preview_in_case, mirrorCard(facts, green = green).description, "$state")
            }
        }
        val texts = File(androidRoot, "app/src/main/res/values/strings_home.xml").readText()
        assertTrue("Glasses screen, off, glasses in the case" in texts, "the English words name the case")
    }

    @Test
    fun `the card draws no black view - no Hud off colour in MirrorCard`() {
        val card = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/home/MirrorCard.kt").readText()
        assertFalse("Hud.OFF" in card || "black" in card, "the copy lies on the zone, never on a black panel")
    }

    @Test
    fun `MirrorCard is a drop-in for the GlassesPreview placeholder and hosts the picture view`() {
        val card = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/home/MirrorCard.kt").readText()
        val placeholder = File(androidRoot, "shell/src/main/kotlin/app/hudcompanion/shell/kit/StatusCard.kt").readText()
        val signature = Regex("""fun show\(\s*on: Boolean,\s*description: CharSequence,\s*\)""")
        assertTrue(signature.containsMatchIn(placeholder), "the placeholder's show(on, description)")
        assertTrue(signature.containsMatchIn(card), "same show(on, description) on the card")
        assertTrue("var on: Boolean" in card && "var on: Boolean" in placeholder, "same readable on")
        assertTrue("GlassesPictureView(" in card, "the card hosts the picture view")
        assertTrue("mirrorLook(" in card, "every panel goes through mirrorLook: no draw path skips the colour rule")
        assertTrue("MeasureSpec.getSize(widthMeasureSpec) / ASPECT" in card && "ASPECT = 2" in card, "576:288")
    }

    @Test
    fun `T1_263b r2 - in the zone, no frame at the screen bounds, no card fill, radius or shadow`() {
        val home = "app/src/main/kotlin/app/hudcompanion/ui/home"
        val card = File(androidRoot, "$home/MirrorCard.kt").readText().substringAfter("internal class MirrorCard(")
        val picture = File(androidRoot, "$home/GlassesPictureView.kt").readText()
        val kit = File(androidRoot, "shell/src/main/kotlin/app/hudcompanion/shell/kit/StatusCard.kt").readText()
        val placeholder = kit.substring(kit.indexOf("public class GlassesPreview("))
        listOf("background", "cornerRadius", "setColor", "elevation", "clipToOutline").forEach { word ->
            assertFalse(word in card, "MirrorCard: $word")
            assertFalse(word in placeholder, "GlassesPreview: $word")
        }
        assertEquals(0, Regex("setStroke\\(").findAll(card).count(), "MirrorCard: no outline")
        assertFalse("foreground" in card || "MirrorZone.edge" in card, "MirrorCard: nothing drawn over the picture")
        assertFalse("clipToOutline" in picture || "style.background" in picture, "the picture: no clip, no page")
        assertTrue("PreviewColours.of(style.night)" in picture, "the picture's unlit pixels are the zone")
    }
}
