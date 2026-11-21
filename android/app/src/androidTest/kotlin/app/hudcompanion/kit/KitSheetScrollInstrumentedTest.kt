// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitBannersActivity
import app.hudcompanion.shell.kit.KitSheet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.379b review B-1, for the bottom sheet: the sheet with the longest text of the kit recipe (PS-51 Forget glasses, a
 * 160 character body) at 360 x 640 dp and font 200 %. The title and the text scroll; Forget and Cancel stay whole
 * inside the screen and a real tap on each reaches its click listener.
 */
class KitSheetScrollInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.BANNERS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var opened: KitBannersActivity? = null

    @After
    fun closeSheet() {
        opened?.let { activity -> instrumentation.runOnMainSync { activity.sheet?.dismiss() } }
    }

    private fun open(
        viewport: Viewport,
        bodyRepeats: Int = 1,
    ): Pair<KitBannersActivity, KitSheet> {
        val activity = rig.show(viewport) as KitBannersActivity
        opened = activity
        instrumentation.runOnMainSync { activity.showSheet(longBody = true, bodyRepeats = bodyRepeats) }
        Thread.sleep(SETTLE_MS)
        return activity to checkNotNull(activity.sheet)
    }

    /** The view's box on the screen in dp (the sheet's own window does not start at the top left corner). */
    private fun View.screenDp(): RectF {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val d = resources.displayMetrics.density
        return RectF(at[0] / d, at[1] / d, (at[0] + width) / d, (at[1] + height) / d)
    }

    private fun assertOnScreen(
        name: String,
        view: View,
        viewport: Viewport,
    ) {
        val box = view.screenDp()
        val inside = box.left >= 0f && box.top >= 0f
        assertTrue("$name $box starts outside the ${viewport.label} screen", inside)
        val within = box.right <= viewport.widthDp && box.bottom <= viewport.heightDp
        assertTrue("$name $box ends outside the ${viewport.label} screen", within)
        assertTrue("$name is not shown", view.isShown)
        assertTrue("$name is cut by its parent", view.getGlobalVisibleRect(Rect()))
    }

    @Test
    fun theActionsOfTheLongestSheetAreWholeOnTheScreenAt360x640Font200() {
        val (_, sheet) = open(Viewport.SMALL_200, LONG_REPEATS)
        val forget = checkNotNull(sheet.confirmButton)
        val cancel = checkNotNull(sheet.dismissButton)
        assertOnScreen("frame", sheet.frame, Viewport.SMALL_200)
        assertOnScreen("Forget", forget, Viewport.SMALL_200)
        assertOnScreen("Cancel", cancel, Viewport.SMALL_200)
        KitChecks.near("Forget height", forget.screenDp().height(), 48f)
        KitChecks.near("Cancel height", cancel.screenDp().height(), 48f)
        assertTrue("the scroll area ends above Forget", sheet.scroll.screenDp().bottom <= forget.screenDp().top + 0.6f)
    }

    @Test
    fun theLongTextScrollsToItsLastLineAt360x640Font200() {
        val (_, sheet) = open(Viewport.SMALL_200, LONG_REPEATS)
        assertTrue("the text is taller than the room, so it scrolls", sheet.scroll.canScrollVertically(1))
        instrumentation.runOnMainSync { sheet.scroll.fullScroll(View.FOCUS_DOWN) }
        Thread.sleep(SETTLE_MS)
        assertFalse("the end of the text is reached", sheet.scroll.canScrollVertically(1))
        val content = sheet.scroll.getChildAt(0)
        val last = sheet.scroll.screenDp().bottom
        assertTrue("the last text line is visible", content.screenDp().bottom <= last + 0.6f)
    }

    /** Taps the middle of [view] in pixels of its own window (the target context's metrics may be stale). */
    private fun tapMiddleOf(
        name: String,
        view: View,
    ) {
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        val x = at[0] + view.width / 2f
        val y = at[1] + view.height / 2f
        try {
            KitChecks.tapPx(x, y)
        } catch (e: IllegalArgumentException) {
            val display = view.resources.displayMetrics
            val screen = "${display.widthPixels}x${display.heightPixels}"
            throw AssertionError("tap on $name at $x,$y px, screen $screen, density ${display.density}", e)
        }
    }

    @Test
    fun aRealTapOnForgetAndOnCancelReachesThemAt360x640Font200() {
        val (activity, sheet) = open(Viewport.SMALL_200)
        tapMiddleOf("Forget", checkNotNull(sheet.confirmButton))
        assertEquals(listOf("Forget"), activity.taps)
        tapMiddleOf("Cancel", checkNotNull(sheet.dismissButton))
        assertEquals(listOf("Forget", "Cancel"), activity.taps)
    }

    @Test
    fun theLongestSheetNeedsNoScrollingWhereItFits() {
        listOf(Viewport.REFERENCE, Viewport.SMALL).forEach { viewport ->
            val (_, sheet) = open(viewport)
            val forget = checkNotNull(sheet.confirmButton)
            assertFalse("no scroll at ${viewport.label}", sheet.scroll.canScrollVertically(1))
            assertOnScreen("Forget at ${viewport.label}", forget, viewport)
            val lowest = maxOf(forget.screenDp().bottom, checkNotNull(sheet.dismissButton).screenDp().bottom)
            val below = sheet.frame.screenDp().bottom - lowest
            assertTrue("padding below the actions at ${viewport.label} is $below", below >= PAD_DP - 0.6f)
        }
    }

    private companion object {
        private const val SETTLE_MS = 700L
        private const val PAD_DP = 24f
        private const val LONG_REPEATS = 3
    }
}
