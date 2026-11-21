// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.kit.allSwitchRows
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * BRIGHT-SLIDER on the emulator, the Display page (SET-1: the row moved there from the Settings root) through the real
 * shell and a fake glasses port ([FakeGlasses] as `GlassesControls.port`): the Auto brightness switch row is there, one
 * real tap sends the auto frame off, a second one on, and the switch follows the stored state. One screenshot of the
 * page (`T1380SHOT bright-slider-settings` in logcat).
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SettingsAutoRowInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val glasses = FakeGlasses()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun wire() {
        glasses.linkUp()
        GlassesControls.port = glasses
        GlassesControls.publish(GlassesSettings(level = 60, auto = true))
    }

    @After
    fun unwire() {
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun settings(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        rig.open(activity, PageId.DISPLAY) // SET-1: the Auto row moved from the Settings root to Display
        return activity
    }

    private fun autoRow(activity: ShellActivity): ListRow {
        val title = rig.target.getString(R.string.app_brightness_auto)
        return rig.onMain { rig.page(activity).allSwitchRows().single { it.titleView.text.toString() == title } }
    }

    private fun tap(row: ListRow) {
        rig.pages.tap(row, rig.onMain { row.width } / rig.target.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun writes() = glasses.settingsWrites.map { it.kind to it.value }

    @Test
    fun aTheAutoRowOnSettingsSendsTheAutoFrameAndFollowsIt() {
        val row = autoRow(settings())
        assertEquals("the switch starts on the glasses' Auto", true, rig.onMain { row.checked })
        tap(row)
        assertEquals("setAutoBrightness" to listOf(0), writes().last())
        assertEquals(false, rig.onMain { row.checked })
        tap(row)
        assertEquals("setAutoBrightness" to listOf(1), writes().last())
        assertEquals(true, rig.onMain { row.checked })
        assertEquals("no level frame from the Auto row: ${writes()}", 2, writes().size)
    }

    @Test
    fun bScreenshotSettingsWithTheAutoRow() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        settings()
        shots.shoot("bright-slider-settings", logcat = true)
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val NIGHT_MS = 2_000L
        const val HOLD_MS = 45_000L
    }
}
