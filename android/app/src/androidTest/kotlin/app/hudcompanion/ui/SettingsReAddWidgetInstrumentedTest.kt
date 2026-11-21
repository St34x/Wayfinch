// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.shell.kit.ListRow
import org.junit.Assert.assertEquals
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * The debug build's Settings > Debug row `Re-add test widget` on the emulator, through the real shell: after the test
 * entry was ticked away, one real tap puts it back into the app's widget entry list (once, however often he taps).
 * One screenshot of the Debug section (`T1380SHOT readd-widget-debug` in logcat) for the side-by-side sheet.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SettingsReAddWidgetInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun rows(root: View): List<ListRow> {
        val group = root as? ViewGroup ?: return emptyList()
        return listOfNotNull(root as? ListRow) + (0 until group.childCount).flatMap { rows(group.getChildAt(it)) }
    }

    private fun readdRow(): ListRow {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        rig.open(activity, PageId.DEBUG) // SET-1: the old debug entry is the Debug page under About > Developer tools
        val want = rig.target.getString(R.string.app_settings_debug_readd_widget)
        val row = rig.onMain { rows(rig.page(activity)).single { it.titleView.text.toString() == want } }
        rig.onMain { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        rig.settle()
        return row
    }

    private fun tap(row: ListRow) {
        rig.pages.tap(row, rig.onMain { row.width / row.resources.displayMetrics.density } / 2f)
        rig.settle()
    }

    @Test
    fun aTheReAddRowPutsTheTickedTestEntryBackOnce() {
        val entries = GlassesOwner.widgetEntries
        entries.done(WidgetEntries.TEST.uid)
        assertEquals(emptyList<Any>(), entries.all().filter { it.uid == WidgetEntries.TEST.uid })
        val row = readdRow()
        tap(row)
        assertEquals(listOf(WidgetEntries.TEST), entries.all().filter { it.uid == WidgetEntries.TEST.uid })
        tap(row)
        assertEquals("a second tap adds no second entry", 1, entries.all().count { it.uid == WidgetEntries.TEST.uid })
    }

    @Test
    fun bScreenshotTheDebugSectionWithTheReAddRow() {
        readdRow()
        shots.shoot("readd-widget-debug", logcat = true)
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        private const val SETTINGS_TAB = 3
        private const val HOLD_MS = 45_000L
    }
}
