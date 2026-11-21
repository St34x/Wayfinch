// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * What the kit PAINTS at rest (review T1.379a I-2): the press ripple must not leave a `surface` square behind a view
 * on a `background` bar. The geometry tests cannot see colour, so these read pixels, once from the ripple drawable
 * alone and once from the real screen behind the back button of a sub-page.
 */
class KitPaintInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun theRippleAloneDrawsNothingAtRest() {
        val style = KitStyle(instrumentation.targetContext)
        val side = style.px(BOX_DP)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        style.ripple().apply { setBounds(0, 0, side, side) }.draw(Canvas(bitmap))
        val painted = (0 until side * side).count { (bitmap.getPixel(it % side, it / side) ushr ALPHA_SHIFT) != 0 }
        assertEquals("pixels the ripple paints at rest", 0, painted)
    }

    @Test
    fun theBackButtonOfASubPageShowsTheBarColourAtRest() {
        val activity = rig.show(Viewport.REFERENCE, subPage = true)
        val bar = activity.findViewById<View>(android.R.id.content).all<AppBar>().single()
        val back = checkNotNull(bar.backButton) { "no back button on a sub-page" }
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        val style = KitStyle(activity)
        val at = IntArray(2).also { back.getLocationOnScreen(it) }
        // a point inside the button but off the arrow: 6 dp from its left edge, 6 dp from its top edge
        val inset = style.px(CORNER_DP)
        val pixel = shot.getPixel(at[0] + inset, at[1] + inset)
        assertEquals("back button corner pixel", hex(style.background), hex(pixel))
        assertTrue("the surface differs from the bar colour, or this proves nothing", style.surface != style.background)
    }

    private fun hex(argb: Int): String = "#%08X".format(argb)

    private companion object {
        const val BOX_DP = 48
        const val CORNER_DP = 6
        const val ALPHA_SHIFT = 24
    }
}
