// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.boundsDp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * The shell under sequences the single-step rows do not make: the bar and Back working in the NEW instance after a
 * recreate, Back stepping sub-page -> tab root -> Home in one run, the right-to-left bar (the physical left-most cell
 * is the LAST tab and selects it), and the tab names under the icons (the 10-OPEN-1 flag, off in the build) at
 * 360 x 640 and font 200 %.
 * Planted negatives: the bar listener lost on a recreate -> the recreate row; a Back that skips Settings' root -> the
 * chain row.
 */
class ShellEdgesInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val extra = mutableListOf<ShellActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun finishExtra() {
        extra.forEach { instrumentation.runOnMainSync { it.finish() } }
    }

    private fun title(id: Int) = rig.target.getString(id)

    private fun selected(activity: ShellActivity): List<Boolean> =
        rig.onMain { rig.bar(activity).cells.map { it.isSelected } }

    /** The resumed shell that is not [old] (the recreated instance), waited for. */
    private fun recreated(old: ShellActivity): ShellActivity {
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end) {
            val now =
                rig.onMain {
                    ActivityLifecycleMonitorRegistry
                        .getInstance()
                        .getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ShellActivity>()
                        .firstOrNull { it !== old }
                }
            if (now != null) return now.also { extra += it }
            Thread.sleep(POLL_MS)
        }
        error("no new shell after the recreate")
    }

    @Test
    fun afterARecreateTheNewBarSwitchesTabsAndBackStillWorks() {
        val old = rig.show()
        rig.tapTab(old, PLUGINS)
        instrumentation.runOnMainSync { old.recreate() }
        val now = recreated(old)
        rig.settle()
        assertEquals(listOf(false, false, true, false), selected(now))
        rig.tapTab(now, SETTINGS)
        assertEquals(title(R.string.app_settings_title), rig.title(now))
        rig.open(now, PageId.ABOUT)
        instrumentation.runOnMainSync { now.recreate() }
        val again = recreated(now)
        rig.settle()
        assertEquals(title(R.string.app_about_title), rig.title(again))
        rig.pressBack()
        assertEquals(title(R.string.app_settings_title), rig.title(again))
        rig.tapTab(again, ASSISTANT)
        assertEquals(title(R.string.app_assistant_title), rig.title(again))
    }

    @Test
    fun backWalksFromASubPageToTheTabRootToHomeInOneRun() {
        val activity = rig.show()
        val home = rig.title(activity)
        rig.tapTab(activity, SETTINGS)
        rig.open(activity, PageId.GLASSES)
        assertEquals(title(R.string.app_glasses_title), rig.title(activity))
        rig.pressBack()
        assertEquals(title(R.string.app_settings_title), rig.title(activity))
        rig.pressBack()
        assertEquals(home, rig.title(activity))
        assertEquals(listOf(true, false, false, false), selected(activity))
        rig.tapTab(activity, SETTINGS)
        assertEquals("Settings came back on a sub-page", title(R.string.app_settings_title), rig.title(activity))
    }

    @Test
    fun inARightToLeftLayoutTheLeftMostCellIsTheLastTabAndSelectsIt() {
        val activity = rig.show()
        rig.onMain { activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        rig.settle()
        val lefts = rig.onMain { rig.bar(activity).cells.map { it.boundsDp().left } }
        assertEquals("the last tab is not the left-most cell", SETTINGS, lefts.indexOf(lefts.min()))
        rig.tapTab(activity, SETTINGS)
        assertEquals(title(R.string.app_settings_title), rig.title(activity))
        assertEquals(listOf(false, false, false, true), selected(activity))
        rig.tapTab(activity, HOME)
        assertEquals(listOf(true, false, false, false), selected(activity))
    }

    @Test
    fun theTabNamesFitUnderTheIconsAt360x640Font200() {
        val activity = rig.show(Viewport.SMALL_200)
        rig.onMain { rig.bar(activity).labels = true }
        rig.settle()
        val problems =
            rig.onMain {
                val bar = rig.bar(activity)
                bar.cells.mapIndexedNotNull { i, cell ->
                    val label = cell.getChildAt(1) as? TextView
                    val layout = label?.layout
                    val cut = layout?.let { it.getEllipsisCount(it.lineCount - 1) > 0 } ?: true
                    val wide = layout != null && layout.getLineWidth(0) > cell.width
                    val tall = cell.height > bar.height
                    if (cut || wide || tall) "cell $i (${label?.text}) cut=$cut wide=$wide tall=$tall" else null
                }
            }
        assertEquals("the names do not fit: $problems", emptyList<String>(), problems)
    }

    private companion object {
        const val HOME = 0
        const val ASSISTANT = 1
        const val PLUGINS = 2
        const val SETTINGS = 3
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
