// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.kit.allSwitchRows
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.ui.pages.SettingsPage
import app.hudcompanion.ui.pages.settingsStore
import app.hudcompanion.ui.pages.versionText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * SET-1 on the emulator, through the real shell with real taps: the Settings tab is the tree of the design (sections
 * Glasses, Phone, About; chevron rows; Notifications with its On / Off; no other card), each row opens its page and
 * Back returns; Display, Weather and units, Background and About hold what the design says; a number row opens the
 * sheet
 * of its stops, a tap on a stop writes the key at once, Back writes nothing, and a stored value that is no stop is one
 * more row. Screenshots of every screen of the tree in the light and the dark theme (`T1380SHOT set1-...` in logcat)
 * for the side-by-side sheet.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SettingsTreeInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val store = SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun startFromTheDefaults() {
        store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        store.set(SettingKeys.WIDGET_EXPERIMENT, true)
        store.set(SettingKeys.BRIGHTNESS_MAX, BRIGHT_FULL)
        store.set(SettingKeys.WEATHER_REFRESH_MINUTES, REFRESH_DEFAULT)
        store.set(SettingKeys.LINK_CONNECTING_LIMIT_S, LIMIT_DEFAULT)
        store.set(SettingKeys.UNITS_METRIC, true)
    }

    @After
    fun putTheNightModeBack() {
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun string(id: Int) = rig.target.getString(id)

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

    private fun row(
        activity: ShellActivity,
        title: Int,
    ): ListRow = rig.onMain { rows(rig.page(activity)).single { it.titleView.text.toString() == string(title) } }

    private fun valueOf(row: ListRow): String = rig.onMain { row.value.toString() }

    private fun tapRow(
        activity: ShellActivity,
        title: Int,
    ) {
        val target = row(activity, title)
        rig.onMain { target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true) }
        rig.settle()
        rig.pages.tap(target, rig.onMain { target.width } / rig.target.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun settings(): ShellActivity = rig.show().also { rig.tapTab(it, SETTINGS_TAB) }

    private fun node(text: String): AccessibilityNodeInfo? =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    private fun tapNode(text: String) {
        val bounds = Rect()
        checkNotNull(node(text)) { "no '$text' in the window in front" }.getBoundsInScreen(bounds)
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        rig.settle()
    }

    private fun open(
        activity: ShellActivity,
        row: Int,
        title: Int,
    ) {
        tapRow(activity, row)
        assertEquals(string(title), rig.title(activity))
    }

    @Test
    fun aTheRootIsTheTreeOfTheDesignWithChevronRowsOnly() {
        val activity = settings()
        // the roster comes from the data the page is built from (RC-3b added Settings > Assistant > Replies)
        val want =
            rig.onMain {
                SettingsPage
                    .sections(activity, KitStyle(activity), settingsStore(activity), {})
                    .flatMap { section -> section.rows.map { it.titleView.text.toString() } }
            }
        assertEquals(string(R.string.app_replies_title), want[want.indexOf(string(R.string.app_settings_voice)) + 1])
        assertEquals(want, titles(activity))
        val words = rig.onMain { texts(rig.page(activity)) }
        val headers =
            listOf(
                R.string.app_settings_section_glasses,
                R.string.app_settings_section_assistant,
                R.string.app_settings_section_phone,
                R.string.app_settings_section_about,
            )
        headers.forEach { assertTrue("header ${string(it)}", string(it) in words) }
        val notifications = valueOf(row(activity, R.string.app_notifications_title))
        assertEquals("Notifications shows its On / Off", string(R.string.app_quick_state_off), notifications)
        assertTrue("no switch on the root", rig.onMain { rig.page(activity).allSwitchRows() }.isEmpty())
        assertFalse("no Auto brightness card on the root", words.contains(string(R.string.app_brightness_auto)))
        assertFalse("no Agents row", words.contains("Agents"))
    }

    @Test
    fun bEveryRowOpensItsPageAndBackComesToSettings() {
        val activity = settings()
        val pages =
            listOf(
                R.string.app_settings_glasses to R.string.app_glasses_title,
                R.string.app_settings_display to R.string.app_settings_display,
                R.string.app_notifications_title to R.string.app_notifications_title,
                R.string.app_settings_voice to R.string.app_voice_title,
                R.string.app_settings_weather_units to R.string.app_settings_weather_units,
                R.string.app_settings_background to R.string.app_settings_background,
                R.string.app_about_title to R.string.app_about_title,
            )
        pages.forEach { (rowTitle, pageTitle) ->
            open(activity, rowTitle, pageTitle)
            assertEquals("a sub-page has no bottom bar", View.GONE, rig.onMain { rig.bar(activity).visibility })
            rig.pressBack()
            assertEquals(string(R.string.app_settings_title), rig.title(activity))
        }
    }

    @Test
    fun cTheDisplayPageHoldsTheWidgetSwitchAutoBrightnessPositionAndTheScale() {
        val activity = settings()
        open(activity, R.string.app_settings_display, R.string.app_settings_display)
        val want =
            listOf(
                R.string.app_display_widget,
                R.string.app_brightness_auto,
                R.string.app_position_title,
                R.string.app_headup_title,
                R.string.app_brightness_scale,
            )
        assertEquals(want.map { string(it) }, titles(activity))
        val switches = rig.onMain { rig.page(activity).allSwitchRows() }.map { it.titleView.text.toString() }
        assertEquals(listOf(string(R.string.app_display_widget), string(R.string.app_brightness_auto)), switches)
        assertEquals("100", valueOf(row(activity, R.string.app_brightness_scale)))
        tapRow(activity, R.string.app_display_widget)
        assertFalse("the widget switch writes its key at once", store.get(SettingKeys.WIDGET_EXPERIMENT))
        tapRow(activity, R.string.app_position_title)
        assertEquals(string(R.string.app_position_title), rig.title(activity))
        rig.pressBack()
        assertEquals(string(R.string.app_settings_display), rig.title(activity))
    }

    @Test
    fun cbTheHeadUpRowShowsTheGlassesSwitchAndOpensTheHeadUpPage() {
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        val activity = settings()
        open(activity, R.string.app_settings_display, R.string.app_settings_display)
        val headUp = row(activity, R.string.app_headup_title)
        assertFalse("disabled until the glasses reported the switch", rig.onMain { headUp.isEnabled })
        tapRow(activity, R.string.app_headup_title)
        assertEquals("a disabled row opens nothing", string(R.string.app_settings_display), rig.title(activity))
        GlassesControls.publish(GlassesSettings(headUp = true, headUpAngle = 30))
        rig.settle()
        assertTrue(rig.onMain { headUp.isEnabled })
        assertEquals(string(R.string.app_quick_state_on), valueOf(headUp))
        tapRow(activity, R.string.app_headup_title)
        assertEquals(string(R.string.app_headup_title), rig.title(activity))
        assertEquals("a sub-page has no bottom bar", View.GONE, rig.onMain { rig.bar(activity).visibility })
        rig.pressBack()
        assertEquals(string(R.string.app_settings_display), rig.title(activity))
        GlassesControls.publish(GlassesSettings(headUp = false, headUpAngle = 30))
        rig.settle()
        assertEquals(string(R.string.app_quick_state_off), valueOf(row(activity, R.string.app_headup_title)))
    }

    @Test
    fun dANumberRowOpensItsStopsAWriteIsAtOnceAndBackWritesNothing() {
        val activity = settings()
        open(activity, R.string.app_settings_display, R.string.app_settings_display)
        tapRow(activity, R.string.app_brightness_scale)
        listOf("42", "50", "100").forEach { assertNotNull("stop $it in the sheet", node(it)) }
        tapNode("50")
        assertEquals("the stop is written at once", BRIGHT_MID, store.get(SettingKeys.BRIGHTNESS_MAX))
        assertEquals("50", valueOf(row(activity, R.string.app_brightness_scale)))
        tapRow(activity, R.string.app_brightness_scale)
        rig.pressBack()
        assertEquals("Back writes nothing", BRIGHT_MID, store.get(SettingKeys.BRIGHTNESS_MAX))
        store.set(SettingKeys.BRIGHTNESS_MAX, BRIGHT_OFF_STOP)
        tapRow(activity, R.string.app_brightness_scale)
        listOf("42", "50", "$BRIGHT_OFF_STOP", "100").forEach { assertNotNull("row $it", node(it)) }
        rig.pressBack()
    }

    @Test
    fun eTheWeatherPageChecksTheUnitAndTheRefreshSheetWritesMinutes() {
        val activity = settings()
        open(activity, R.string.app_settings_weather_units, R.string.app_settings_weather_units)
        val thirty = string(R.string.app_minutes).replace("%1\$d", "30")
        assertEquals(thirty, valueOf(row(activity, R.string.app_weather_refresh)))
        val metric = row(activity, R.string.app_units_metric)
        val imperial = row(activity, R.string.app_units_imperial)
        assertTrue("both are choice rows (RowTrailing.Check)", metric.isChoice && imperial.isChoice)
        assertEquals(View.VISIBLE, rig.onMain { metric.checkView?.visibility })
        assertEquals(View.INVISIBLE, rig.onMain { imperial.checkView?.visibility })
        tapRow(activity, R.string.app_units_imperial)
        assertFalse("units.metric is written at once", store.get(SettingKeys.UNITS_METRIC))
        assertEquals(View.INVISIBLE, rig.onMain { metric.checkView?.visibility })
        assertEquals(View.VISIBLE, rig.onMain { imperial.checkView?.visibility })
        tapRow(activity, R.string.app_weather_refresh)
        tapNode(string(R.string.app_minutes).replace("%1\$d", "60"))
        assertEquals(REFRESH_HOUR, store.get(SettingKeys.WEATHER_REFRESH_MINUTES))
    }

    @Test
    fun fTheBackgroundPageHoldsTheBadgeSwitchAndTheConnectLimit() {
        val activity = settings()
        open(activity, R.string.app_settings_background, R.string.app_settings_background)
        assertEquals(
            listOf(string(R.string.app_settings_app_icon_badge), string(R.string.app_link_limit)),
            titles(activity),
        )
        assertEquals("40 s", valueOf(row(activity, R.string.app_link_limit)))
        tapRow(activity, R.string.app_link_limit)
        assertNotNull("No limit is a stop", node(string(R.string.app_link_limit_none)))
        tapNode(string(R.string.app_link_limit_none))
        assertEquals(0, store.get(SettingKeys.LINK_CONNECTING_LIMIT_S))
        assertEquals(string(R.string.app_link_limit_none), valueOf(row(activity, R.string.app_link_limit)))
    }

    @Test
    fun gTheAboutPageShowsTheVersionAsAFactAndTheCreditAsARow() {
        val activity = settings()
        open(activity, R.string.app_about_title, R.string.app_about_title)
        val version = row(activity, R.string.app_about_version)
        assertTrue("the version is a value", valueOf(version).isNotEmpty())
        assertFalse("the version row is no target", rig.onMain { version.hasOnClickListeners() })
        assertEquals("the same version as the Settings row", versionText(rig.target), valueOf(version))
        assertEquals(string(R.string.app_about_weather_value), valueOf(row(activity, R.string.app_about_weather_title)))
    }

    private fun shootTree(theme: String) {
        val activity = settings()
        shots.shoot("set1-f1-settings-$theme", logcat = true)
        open(activity, R.string.app_settings_display, R.string.app_settings_display)
        shots.shoot("set1-f2-display-$theme", logcat = true)
        tapRow(activity, R.string.app_brightness_scale)
        shots.shoot("set1-f5-sheet-$theme", logcat = true)
        rig.pressBack()
        rig.pressBack()
        open(activity, R.string.app_settings_weather_units, R.string.app_settings_weather_units)
        shots.shoot("set1-f6-weather-$theme", logcat = true)
        rig.pressBack()
        open(activity, R.string.app_settings_background, R.string.app_settings_background)
        shots.shoot("set1-f7-background-$theme", logcat = true)
        rig.pressBack()
        open(activity, R.string.app_about_title, R.string.app_about_title)
        shots.shoot("set1-f8-about-$theme", logcat = true)
    }

    @Test
    fun hScreenshotsOfTheTreeInTheLightTheme() {
        display.shell("cmd uimode night no")
        Thread.sleep(NIGHT_MS)
        shootTree("light")
    }

    @Test
    fun iScreenshotsOfTheTreeInTheDarkTheme() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        shootTree("dark")
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val BRIGHT_FULL = 100
        const val BRIGHT_MID = 50
        const val BRIGHT_OFF_STOP = 60
        const val REFRESH_DEFAULT = 30
        const val REFRESH_HOUR = 60
        const val LIMIT_DEFAULT = 40
        const val NIGHT_MS = 2_000L
        const val HOLD_MS = 45_000L
    }
}
