// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.RadioButton
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The Check trailing and the read-only value on the debug settings gallery (DS-FAN, design settings-subpages 3.1 T4 and
 * T5): the chosen row of a card has the 24 dp `check` glyph in `on_surface` at the chevron's place and the other
 * nothing, a tap moves it, TalkBack reads a checkable choice; a value row with no opener has no chevron, no listener,
 * no press state and is not a target.
 */
class KitCheckRowInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, GALLERY)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun rows(viewport: Viewport = Viewport.REFERENCE): Pair<KitStyle, List<ListRow>> {
        val activity = rig.show(viewport)
        return KitStyle(activity) to activity.findViewById<View>(android.R.id.content).all<ListRow>()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST") // reason: result is set by block() on the main thread before the cast
        return result as T
    }

    private fun titled(
        rows: List<ListRow>,
        title: String,
    ): ListRow = rows.first { it.titleView.text.toString() == title }

    /** A real touch in the middle of [row], after it was scrolled into view. */
    private fun tap(row: ListRow) {
        instrumentation.runOnMainSync { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        Thread.sleep(SETTLE_MS)
        val at = IntArray(2).also { row.getLocationOnScreen(it) }
        val x = at[0] + row.width / 2f
        val y = at[1] + row.height / 2f
        val down = SystemClock.uptimeMillis()
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + TAP_MS, MotionEvent.ACTION_UP, x, y, 0))
        Thread.sleep(SETTLE_MS)
    }

    @Test
    fun theChosenRowHasTheCheckAndTheOtherNothingAtTheSamePlace() {
        val (_, all) = rows()
        val metric = titled(all, "Metric")
        val imperial = titled(all, "Imperial")
        assertTrue(metric.isChoice && imperial.isChoice)
        assertEquals(View.VISIBLE, metric.checkView?.visibility)
        assertEquals(View.INVISIBLE, imperial.checkView?.visibility)
        val chevron = checkNotNull(titled(all, "Weather data").chevronView).boundsDp()
        val check = checkNotNull(metric.checkView).boundsDp()
        assertEquals("a 24 dp glyph", 24f, check.width(), 0.6f)
        assertEquals("at the chevron's place", chevron.right, check.right, 0.6f)
        val other = checkNotNull(imperial.checkView).boundsDp()
        assertEquals("the empty place of the other row is the same", check.left, other.left, 0.6f)
    }

    @Test
    fun theCheckIsTheGlyphOfTheDesignInOnSurfaceAndNothingElse() {
        val (style, all) = rows()
        val view = checkNotNull(titled(all, "Metric").checkView)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync { view.draw(Canvas(bitmap)) }
        val w = bitmap.width
        val pixels = IntArray(w * bitmap.height).also { bitmap.getPixels(it, 0, w, 0, 0, w, bitmap.height) }
        val ink = pixels.filter { it != 0 }
        assertTrue("the ink is on_surface only", ink.all { it == style.onSurface })
        val cell = view.width / GRID
        assertEquals("21 cells of the design's check", CELLS * cell * cell, ink.size)
    }

    @Test
    fun aTapMovesTheCheckToTheTappedRow() {
        val (_, all) = rows()
        val metric = titled(all, "Metric")
        val imperial = titled(all, "Imperial")
        tap(imperial)
        assertEquals(listOf(false, true), onMain { listOf(metric.checked, imperial.checked) })
        assertEquals(View.INVISIBLE, onMain { metric.checkView?.visibility })
        assertEquals(View.VISIBLE, onMain { imperial.checkView?.visibility })
        tap(imperial)
        assertTrue("the chosen row stays chosen", onMain { imperial.checked })
    }

    @Test
    fun talkBackReadsACheckableChoiceCheckedOnTheChosenRow() {
        val (_, all) = rows()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        instrumentation.runOnMainSync {
            listOf("Metric", "Imperial").forEach { nodes += titled(all, it).createAccessibilityNodeInfo() }
        }
        assertEquals(listOf(true, true), nodes.map { it.isCheckable })
        assertEquals(listOf(true, false), nodes.map { it.isChecked })
        assertEquals(RadioButton::class.java.name, nodes[0].className.toString())
    }

    @Test
    fun aValueWithNoOpenerHasNoChevronNoListenerAndIsNotATarget() {
        val (style, all) = rows()
        val facts = titled(all, "Software version")
        assertNull("no chevron", facts.chevronView)
        assertFalse("no click listener", onMain { facts.hasOnClickListeners() })
        assertFalse("not clickable", facts.isClickable)
        val value = facts.all<TextView>().first { it.text.toString() == "1.0 (5336)" }
        assertEquals("label muted", style.muted, value.currentTextColor)
        assertEquals("the value ends at the row's end", facts.boundsDp().right, value.boundsDp().right, 0.6f)
        tap(facts)
        assertFalse("no press state", onMain { facts.isPressed })
        val opens = titled(all, "Weather data")
        assertNotNull("the value that opens has a chevron", opens.chevronView)
        assertTrue("and is a target", opens.isClickable)
    }

    private companion object {
        const val GALLERY = "app.hudcompanion.debug.KitSettingsGalleryActivity"
        const val TAP_MS = 50L
        const val SETTLE_MS = 600L
        const val GRID = 16
        const val CELLS = 21
    }
}
