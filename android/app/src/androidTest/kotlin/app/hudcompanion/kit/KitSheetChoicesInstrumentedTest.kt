// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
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
 * The choice list of the bottom sheet (the behaviour of the Display time chooser): one row per choice, the chosen one
 * shows the Check and is marked selected (TalkBack: a checked choice, state `Selected`), a real tap on a row closes
 * the sheet and then picks its index,
 * Back and a tap on the dimmed page close it and pick nothing, the rows are targets of at least 48 dp.
 */
class KitSheetChoicesInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.BANNERS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var opened: KitBannersActivity? = null

    @After
    fun closeSheet() {
        opened?.let { activity -> instrumentation.runOnMainSync { activity.sheet?.dismiss() } }
    }

    private fun open(selected: Int? = 1): Pair<KitBannersActivity, KitSheet> {
        val activity = rig.show(Viewport.REFERENCE) as KitBannersActivity
        opened = activity
        instrumentation.runOnMainSync { activity.showChoices(selected) }
        Thread.sleep(SETTLE_MS)
        return activity to checkNotNull(activity.sheet)
    }

    private fun textsOf(row: android.view.View): List<String> = row.all<TextView>().map { it.text.toString() }

    @Test
    fun oneRowPerChoiceInOrderAndTheChosenOneHasTheCheck() {
        val (_, sheet) = open(selected = 1)
        assertEquals(listOf("3 s", "5 s", "10 s"), sheet.rows.map { it.titleView.text.toString() })
        assertEquals(listOf(false, true, false), sheet.rows.map { it.checkView?.visibility == View.VISIBLE })
        assertTrue("a row says the word Selected", sheet.rows.none { "Selected" in textsOf(it) })
        assertEquals(listOf(false, true, false), sheet.rows.map { it.isSelected })
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        instrumentation.runOnMainSync { sheet.rows.mapTo(nodes) { it.createAccessibilityNodeInfo() } }
        assertEquals("checkable choices", listOf(true, true, true), nodes.map { it.isCheckable })
        assertEquals("the chosen one is checked", listOf(false, true, false), nodes.map { it.isChecked })
        assertEquals(listOf(null, "Selected", null), nodes.map { it.stateDescription?.toString() })
        assertTrue("no confirm and no dismiss button", sheet.confirmButton == null && sheet.dismissButton == null)
        ScreenConformance().shoot("ds25-choices-sheet-${Viewport.REFERENCE.label}", logcat = true)
    }

    @Test
    fun withNoChosenRowNoRowHasTheCheckAndNoneIsMarked() {
        val (_, sheet) = open(selected = null)
        assertTrue("a row has the check", sheet.rows.none { it.checkView?.visibility == View.VISIBLE })
        assertTrue("a row is marked", sheet.rows.none { it.isSelected })
    }

    @Test
    fun everyRowIsATargetOfAtLeast48dp() {
        val (_, sheet) = open()
        sheet.rows.forEach { row ->
            val height = row.boundsDp().height()
            assertTrue("row ${row.titleView.text} is $height dp high", height >= 48f - 0.6f)
            assertTrue("row ${row.titleView.text} is not clickable", row.isClickable)
        }
    }

    @Test
    fun aRealTapOnARowClosesTheSheetAndPicksItsIndex() {
        val (activity, sheet) = open()
        val row = sheet.rows[2]
        val at = IntArray(2).also { row.getLocationOnScreen(it) }
        KitChecks.tapPx(at[0] + row.width / 2f, at[1] + row.height / 2f)
        Thread.sleep(SETTLE_MS)
        assertFalse("the sheet is still showing", sheet.isShowing)
        assertEquals(listOf("pick 2"), activity.taps)
    }

    @Test
    fun backClosesTheSheetAndPicksNothing() {
        val (activity, sheet) = open()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        Thread.sleep(SETTLE_MS)
        assertFalse("the sheet is still showing", sheet.isShowing)
        assertTrue("something was picked: ${activity.taps}", activity.taps.isEmpty())
    }

    @Test
    fun aTapOnTheDimmedPageClosesTheSheetAndPicksNothing() {
        val (activity, sheet) = open()
        KitChecks.tapScreen(SCRIM_X_DP, SCRIM_Y_DP)
        Thread.sleep(SETTLE_MS)
        assertFalse("the sheet is still showing", sheet.isShowing)
        assertTrue("something was picked: ${activity.taps}", activity.taps.isEmpty())
    }

    private companion object {
        private const val SETTLE_MS = 700L

        /** On the dimmed page below the status bar (a tap there goes to System UI: refused), above the sheet. */
        private const val SCRIM_X_DP = 206f
        private const val SCRIM_Y_DP = 120f
    }
}
