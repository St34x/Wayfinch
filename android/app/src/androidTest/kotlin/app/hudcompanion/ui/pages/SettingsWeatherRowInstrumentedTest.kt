// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Rect
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import app.hudcompanion.weather.WeatherAsk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * WEATHER-ASK-TAP on the emulator: Settings > Weather and units through the real shell (SET-1's tree), a real tap on
 * the row "Weather location" while
 * the coarse location is granted (by `uiAutomation`, as `AlwaysOnPathInstrumentedTest` does for the notifications).
 * The tap opens the system page of THIS app (the activity in front is the system settings, its intent carries the
 * action and `package:` + the running package name, read from `dumpsys`); Back returns to the app.
 *
 * The revoke itself is not done here: Android ends the app's process when a runtime permission is revoked, and the
 * test runs in that process (the same reason `AlwaysOnPathInstrumentedTest` never revokes); in the app the page is
 * then built anew and reads the permission at once. So the return refresh is proven with [WeatherAsk.test] standing
 * in for the permission: granted at the tap, not granted when Back brings the app to the front, and the row changes
 * from Allowed to Not allowed.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SettingsWeatherRowInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = rig.target

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(target.packageName, WeatherAsk.PERMISSION)
        WeatherAsk.test = null
    }

    @After
    fun unwire() {
        WeatherAsk.test = null
        display.shell("am force-stop $SETTINGS") // never leave the system page in front of the next test
    }

    /** Settings > Weather and units (SET-1: the Weather location row lives on that page of the settings tree). */
    private fun settings(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        tap(row(activity, target.getString(R.string.app_settings_weather_units)))
        return activity
    }

    private fun weatherRow(activity: ShellActivity): ListRow =
        row(activity, target.getString(R.string.app_settings_weather_location))

    /** The row titled [title] on the page in front, scrolled into view. */
    private fun row(
        activity: ShellActivity,
        title: String,
    ): ListRow {
        val row =
            rig.onMain { rig.page(activity).all<ListRow>().singleOrNull { it.titleView.text.toString() == title } }
                ?: throw AssertionError("no row \"$title\": ${whereAmI(activity)}")
        rig.onMain { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        rig.settle()
        return row
    }

    /** What the window holds when the row is not found: the stage, the page title and the row titles. */
    private fun whereAmI(activity: ShellActivity): String {
        val stage = rig.stage(activity)
        val page =
            runCatching {
                rig.onMain {
                    val frame = rig.page(activity)
                    val titles = frame.all<ListRow>().map { it.titleView.text.toString() }
                    "page=${frame.appBar.titleView.text} rows=$titles"
                }
            }.getOrElse { "page unreadable: $it" }
        return "stage=$stage $page"
    }

    private fun shownWord(activity: ShellActivity): String {
        val allowed = target.getString(R.string.app_settings_weather_allowed)
        val not = target.getString(R.string.app_settings_weather_not_allowed)
        val row = weatherRow(activity)
        val texts = rig.onMain { row.all<TextView>().map { it.text.toString() } }
        return texts.single { it == allowed || it == not }
    }

    private fun tap(row: ListRow) {
        rig.pages.tap(row, rig.onMain { row.width } / rig.target.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun until(
        what: String,
        condition: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("not reached in $WAIT_MS ms: $what", condition())
    }

    /** The activity dump of the device, as of now. */
    private val activities: String get() = display.shell("dumpsys activity activities")

    private val systemPageUp: Boolean get() = activities.lines().any { "ResumedActivity" in it && SETTINGS in it }

    /**
     * Back from the system page: ONE press, then wait for the app's activity to be resumed; a second press only if it
     * did not come back in [WAIT_MS]. A second press while the first is still bringing the app to the front lands in
     * the app itself and leaves Settings for Home (seen on an emulator run: stage RESUMED, page Home).
     * Returns the number of presses, for the messages.
     */
    private fun backToTheApp(activity: ShellActivity): Int {
        var presses = 0
        while (presses < BACKS && rig.stage(activity) != Stage.RESUMED) {
            rig.pressBack()
            presses++
            val end = System.currentTimeMillis() + WAIT_MS
            while (rig.stage(activity) != Stage.RESUMED && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        }
        until("the app is in front again after $presses Back press(es)") { rig.stage(activity) == Stage.RESUMED }
        rig.settle()
        return presses
    }

    @Test
    fun aGrantedTapOpensThisAppsPageInTheSystemSettingsAndBackComesBack() {
        val activity = settings()
        val allowed = target.getString(R.string.app_settings_weather_allowed)
        assertEquals("the permission is granted: the row says so", allowed, shownWord(activity))
        tap(weatherRow(activity))
        until("the system settings is the activity in front") { systemPageUp }
        val intent = "act=android.settings.APPLICATION_DETAILS_SETTINGS dat=package:${target.packageName}"
        assertTrue("the intent of the page: $intent", intent in activities)
        val presses = backToTheApp(activity)
        assertEquals("nothing was revoked: the row still says Allowed ($presses Back)", allowed, shownWord(activity))
    }

    @Test
    fun bTheRowFollowsToNotAllowedWhenBackBringsTheAppToTheFront() {
        WeatherAsk.test = { true }
        val activity = settings()
        assertEquals(target.getString(R.string.app_settings_weather_allowed), shownWord(activity))
        tap(weatherRow(activity))
        until("the system settings is the activity in front") { systemPageUp }
        WeatherAsk.test = { false } // what a revoke in the system settings amounts to for the row
        val presses = backToTheApp(activity)
        val not = target.getString(R.string.app_settings_weather_not_allowed)
        until("the row shows $not ($presses Back)") { shownWord(activity) == not }
    }

    @Test
    fun cScreenshotSettingsWithTheWeatherRow() {
        val activity = settings()
        weatherRow(activity)
        shots.shoot("weather-ask-tap-settings", logcat = true)
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SETTINGS = "com.android.settings"
        const val SETTINGS_TAB = 3
        const val WAIT_MS = 15_000L
        const val POLL_MS = 250L
        const val HOLD_MS = 45_000L
        const val BACKS = 3
    }
}
