// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Instrumentation
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.debug.AboutActivity
import app.hudcompanion.debug.LinkSettingsActivity
import app.hudcompanion.shell.kit.ListRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * SET-1 (operator 2026-11-17, replaces the T1.383a flat debug section of the Settings tab): in the debug build the
 * About page ends with the group Developer tools, Export log first and Debug second; one real tap on Debug opens the
 * Debug page, and one real tap on its rows opens the Link settings and About this build screens. There is no Prototype
 * row anywhere. Its absence from release is `HomeWordsTest` (source sets) plus `checkReleaseApk`.
 */
class DeveloperToolsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun tearDown() = monitors.forEach { instrumentation.removeMonitor(it) }

    private fun rows(root: View): List<ListRow> {
        val group = root as? ViewGroup ?: return emptyList()
        return listOfNotNull(root as? ListRow) + (0 until group.childCount).flatMap { rows(group.getChildAt(it)) }
    }

    private fun texts(root: View): List<String> {
        val own = listOfNotNull((root as? TextView)?.text?.toString())
        val inside = (root as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }
        return own + inside.orEmpty()
    }

    private fun titles(activity: ShellActivity): List<String> =
        rig.onMain { rows(rig.page(activity)).map { it.titleView.text.toString() } }

    private fun tapRow(
        activity: ShellActivity,
        title: Int,
    ) {
        val want = rig.target.getString(title)
        val row = rig.onMain { rows(rig.page(activity)).single { it.titleView.text.toString() == want } }
        rig.pages.tap(row, rig.onMain { row.width / row.resources.displayMetrics.density } / 2f)
        rig.settle()
    }

    private fun aboutPage(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        rig.open(activity, PageId.ABOUT)
        return activity
    }

    @Test
    fun theAboutPageEndsWithDeveloperToolsExportLogFirstAndDebugSecond() {
        val activity = aboutPage()
        val rows = titles(activity)
        val export = rig.target.getString(R.string.app_about_export_log)
        val debug = rig.target.getString(R.string.app_settings_debug_section)
        assertEquals(listOf(export, debug), rows.takeLast(2))
        val words = rig.onMain { texts(rig.page(activity)) }
        assertTrue("the group header is there", rig.target.getString(R.string.app_about_dev) in words)
        assertFalse("no Prototype row", rows.any { it.contains("Prototype") })
    }

    @Test
    fun theDebugRowOpensTheDebugPageAndItsRowsOpenTheOldScreens() {
        val activity = aboutPage()
        tapRow(activity, R.string.app_settings_debug_section)
        assertEquals(rig.target.getString(R.string.app_settings_debug_section), rig.title(activity))
        val want =
            listOf(
                R.string.app_settings_debug_link,
                R.string.app_settings_debug_about,
                R.string.app_settings_debug_readd_widget,
            )
        assertEquals(want.map { rig.target.getString(it) }, titles(activity))
        opens(activity, R.string.app_settings_debug_link, LinkSettingsActivity::class.java)
        opens(activity, R.string.app_settings_debug_about, AboutActivity::class.java)
    }

    private fun opens(
        activity: ShellActivity,
        title: Int,
        screen: Class<*>,
    ) {
        val monitor = instrumentation.addMonitor(screen.name, null, false).also { monitors += it }
        tapRow(activity, title)
        val opened = monitor.waitForActivityWithTimeout(WAIT_MS)
        assertNotNull("the ${rig.target.getString(title)} row did not open ${screen.simpleName}", opened)
        opened?.let { instrumentation.runOnMainSync { it.finish() } }
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val WAIT_MS = 10_000L
    }
}
