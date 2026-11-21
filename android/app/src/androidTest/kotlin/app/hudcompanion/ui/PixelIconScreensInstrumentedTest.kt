// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.allViews
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * Break attempts on the pixel icon set (T1.422) on the real screens: on each of the four tabs of the shell (Home with
 * the glasses tile, Assistant, Plugins, Settings with its chevrons), in the light and the dark theme, at 412 x 915 and
 * at 360 x 640 with font 200 %, every glyph view that is shown draws ink (no blank icon); the bar has its four tab
 * glyphs on every tab; in a right-to-left layout the chevron is the horizontal mirror of its left-to-right drawing.
 * One screenshot per screen goes to logcat as `T1380SHOT t1422-<tab>-<theme>-<viewport>` lines.
 */
class PixelIconScreensInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun glyphViews(activity: ShellActivity): List<View> =
        rig.onMain {
            activity
                .findViewById<View>(android.R.id.content)
                .allViews()
                .filter { it.javaClass.simpleName == "GlyphView" && it.isShown }
        }

    private fun draw(view: View): Bitmap {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap
    }

    private fun ink(view: View): Int =
        rig.onMain {
            val bitmap = draw(view)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            pixels.count { it != 0 }
        }

    private fun everyScreen(
        viewport: Viewport,
        dark: Boolean,
        tabs: List<Int>,
        shots: Boolean,
    ) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val activity = rig.show(viewport)
        val night = rig.onMain { activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
        assertEquals("the shell is in the dark theme: $dark", dark, night == Configuration.UI_MODE_NIGHT_YES)
        val theme = if (dark) "dark" else "light"
        val problems = mutableListOf<String>()
        for (tab in tabs) {
            if (tab != 0) rig.tapTab(activity, tab)
            val glyphs = glyphViews(activity)
            println("T1422 ${TABS[tab]} $theme ${viewport.label}: ${glyphs.size} glyph views")
            if (glyphs.size < TAB_GLYPHS) problems += "${TABS[tab]}: only ${glyphs.size} glyph views, want four"
            glyphs.forEachIndexed { i, view ->
                if (ink(view) == 0) problems += "${TABS[tab]} glyph $i (${view.width}x${view.height}) is blank"
            }
            if (shots) harness.inspect(activity, "t1422-${TABS[tab]}-$theme", viewport, logcat = true)
        }
        assertEquals(problems.toString(), emptyList<String>(), problems)
    }

    private val allTabs = listOf(0, 1, 2, 3)

    @Test
    fun noBlankIconOnAnyTabAt412x915Light() =
        everyScreen(Viewport.REFERENCE, dark = false, tabs = allTabs, shots = true)

    @Test
    fun noBlankIconOnAnyTabAt412x915Dark() = everyScreen(Viewport.REFERENCE, dark = true, tabs = allTabs, shots = true)

    @Test
    fun noBlankIconOnAnyTabAt360x640Font200Light() =
        everyScreen(Viewport.SMALL_200, dark = false, tabs = allTabs, shots = false)

    @Test
    fun noBlankIconOnAnyTabAt360x640Font200Dark() =
        everyScreen(Viewport.SMALL_200, dark = true, tabs = allTabs, shots = false)

    @Test
    fun homeAt360x640Font200Screenshots() {
        everyScreen(Viewport.SMALL_200, dark = false, tabs = listOf(0), shots = true)
        everyScreen(Viewport.SMALL_200, dark = true, tabs = listOf(0), shots = true)
    }

    @Test
    fun inRightToLeftTheSettingsChevronsAreTheMirrorOfTheirLeftToRightDrawing() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        val barTop = screenY(rig.bar(activity))
        val chevrons = glyphViews(activity).filter { screenY(it) < barTop }
        assertTrue("no chevron on the Settings page", chevrons.isNotEmpty())
        val before = rig.onMain { chevrons.map { draw(it) } }
        rig.onMain { activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        rig.settle()
        val after = rig.onMain { chevrons.map { draw(it) } }
        val flipped = before.zip(after).count { (ltr, rtl) -> mirrored(ltr, rtl) }
        assertEquals("of ${chevrons.size} chevrons, the mirrored ones", chevrons.size, flipped)
    }

    private fun screenY(view: View): Int = rig.onMain { IntArray(2).also { view.getLocationOnScreen(it) }[1] }

    private fun mirrored(
        ltr: Bitmap,
        rtl: Bitmap,
    ): Boolean =
        (0 until ltr.width).all { x ->
            (0 until ltr.height).all { y -> ltr.getPixel(x, y) == rtl.getPixel(ltr.width - 1 - x, y) }
        }

    private companion object {
        val TABS = listOf("home", "assistant", "plugins", "settings")
        const val SETTINGS = 3
        const val TAB_GLYPHS = 4
        const val NIGHT_MS = 2_000L
    }
}
