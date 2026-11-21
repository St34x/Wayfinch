// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.kit.all
import app.hudcompanion.kit.allSwitchRows
import app.hudcompanion.notifications.PhoneNotificationListener
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * NF-5 on the emulator: Settings -> Notifications through the real shell, real taps, the real settings store. The
 * screens are driven the way the user does (a tap on the Settings row, on the switches, on a sheet row found in the
 * accessibility tree of the window in front). Screenshots of the page, the Display time sheet and the access ask go to
 * logcat (`T1380SHOT nf5-...`). The access is never granted here, so the master's ask always comes.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class NotificationsPageInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private val store get() = SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})

    @Before
    fun fresh() {
        resetSettings()
        display.shell("cmd notification disallow_listener ${rig.target.packageName}/${PhoneNotificationListener.NAME}")
        display.shell("cmd uimode night no")
    }

    @After
    fun restore() {
        resetSettings()
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun resetSettings() {
        val s = store
        s.set(SettingKeys.NOTIFICATIONS_ENABLED, SettingKeys.NOTIFICATIONS_ENABLED.default)
        s.set(SettingKeys.NOTIFICATION_AUTO_DISPLAY, SettingKeys.NOTIFICATION_AUTO_DISPLAY.default)
        s.set(SettingKeys.NOTIFICATION_DND, SettingKeys.NOTIFICATION_DND.default)
        s.set(SettingKeys.NOTIFICATION_MASK_CODES, SettingKeys.NOTIFICATION_MASK_CODES.default)
        s.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, SettingKeys.NOTIFICATION_DISPLAY_TIME_S.default)
        s.set(SettingKeys.NOTIFICATION_APPS, SettingKeys.NOTIFICATION_APPS.default)
    }

    private fun page(): ShellActivity {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS_TAB)
        val title = rig.target.getString(R.string.app_notifications_title)
        val row =
            rig.onMain {
                rig.page(activity).all<ListRow>().single { it.titleView.text == title && it.chevronView != null }
            }
        tap(row)
        return activity
    }

    private fun tap(row: ListRow) {
        rig.onMain { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        rig.settle()
        rig.pages.tap(row, rig.onMain { row.width } / rig.target.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun switches(activity: ShellActivity): List<ListRow> = rig.onMain { rig.page(activity).allSwitchRows() }

    private fun switchTitled(
        activity: ShellActivity,
        title: Int,
    ): ListRow {
        val text = rig.target.getString(title)
        return switches(activity).single { rig.onMain { it.titleView.text.toString() } == text }
    }

    private fun isOn(
        activity: ShellActivity,
        title: Int,
    ): Boolean {
        val row = switchTitled(activity, title)
        return rig.onMain { row.checked }
    }

    private fun ownTitles(): List<String> =
        listOf(
            R.string.app_notifications_title,
            R.string.app_notifications_auto_display,
            R.string.app_notifications_dnd,
            R.string.app_notifications_hide_codes,
        ).map { rig.target.getString(it) }

    private fun appRows(activity: ShellActivity): List<ListRow> {
        val own = ownTitles()
        return switches(activity).filter { rig.onMain { it.titleView.text.toString() } !in own }
    }

    /** The four rows of the Display card, in the order the page shows them. */
    private fun displayTitles(): List<Int> =
        listOf(
            R.string.app_notifications_auto_display,
            R.string.app_notifications_dnd,
            R.string.app_notifications_display_time,
            R.string.app_notifications_hide_codes,
        )

    /** The screen x of a row's title: the icons of a card are all or none, so the rows of a card share it. */
    private fun titleXOf(
        activity: ShellActivity,
        title: Int,
    ): Int {
        val text = rig.target.getString(title)
        return rig.onMain {
            val row = rig.page(activity).all<ListRow>().first { it.titleView.text.toString() == text }
            IntArray(2).also { row.titleView.getLocationOnScreen(it) }[0]
        }
    }

    /** The titles of the page's own switch rows (the master and the Display card) that start with an image. */
    private fun iconTitles(activity: ShellActivity): List<String> {
        val rows = switches(activity)
        return rig.onMain {
            rows
                .filter { it.titleView.text.toString() in ownTitles() && it.all<ImageView>().isNotEmpty() }
                .map { it.titleView.text.toString() }
        }
    }

    private fun node(text: String): AccessibilityNodeInfo? =
        instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    private fun tapNode(text: String) {
        val node = checkNotNull(node(text)) { "no '$text' in the window in front" }
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        display.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        rig.settle()
    }

    private fun timeRow(activity: ShellActivity): ListRow {
        val title = rig.target.getString(R.string.app_notifications_display_time)
        return rig.onMain { rig.page(activity).all<ListRow>().single { it.titleView.text == title } }
    }

    private fun seconds(s: Int) = rig.target.getString(R.string.app_notifications_seconds, s)

    @Test
    fun aTheSettingsRowOpensThePageWithTheFreshStateAndBackComesBack() {
        val activity = page()
        assertEquals(rig.target.getString(R.string.app_notifications_title), rig.title(activity))
        assertFalse("master off", isOn(activity, R.string.app_notifications_title))
        assertFalse("Auto display off", isOn(activity, R.string.app_notifications_auto_display))
        assertTrue("Don't disturb on", isOn(activity, R.string.app_notifications_dnd))
        assertTrue("Hide codes on", isOn(activity, R.string.app_notifications_hide_codes))
        assertTrue("launcher apps are listed", appRows(activity).isNotEmpty())
        assertTrue("no app is on", appRows(activity).none { rig.onMain { it.checked } })
        val labels = appRows(activity).map { rig.onMain { it.titleView.text.toString() } }
        assertEquals("sorted by label", labels.sortedBy { it.lowercase() }, labels)
        val packages = rig.target.packageManager
        val ours = rig.target.applicationInfo
        val own = ours.loadLabel(packages).toString()
        assertFalse("our own app is not listed", own in labels)
        val time = timeRow(activity)
        assertNotNull(rig.onMain { time.chevronView })
        val glyphs = "no glyph on the master card or the Display card until the set draws them"
        assertEquals(glyphs, emptyList<String>(), iconTitles(activity))
        val starts = displayTitles().map { id -> titleXOf(activity, id) }
        assertEquals("the Display card's rows start their text at one x: $starts", 1, starts.toSet().size)
        val apps = appRows(activity)
        val shown = rig.onMain { apps.count { row -> row.all<ImageView>().singleOrNull()?.drawable != null } }
        assertEquals("every app row shows its launcher icon", apps.size, shown)
        rig.pressBack()
        assertEquals(rig.target.getString(R.string.app_settings_title), rig.title(activity))
    }

    @Test
    fun bShotDefaultPage() {
        page()
        shots.shoot("nf5-notifications-default", logcat = true)
    }

    @Test
    fun cShotReferenceLikePageSheetAndAsk() {
        val s = store
        s.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        s.set(SettingKeys.NOTIFICATION_AUTO_DISPLAY, true)
        val activity = page()
        appRows(activity).take(THREE).forEach { tap(it) }
        rig.onMain { rig.page(activity).scroll.scrollTo(0, 0) }
        rig.settle()
        shots.shoot("nf5-notifications-reference-state", logcat = true)
        tap(timeRow(activity))
        shots.shoot("nf5-notifications-time-sheet", logcat = true)
        rig.pressBack()
        s.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        rig.pressBack()
        val again = page()
        tap(switchTitled(again, R.string.app_notifications_title))
        shots.shoot("nf5-notifications-ask", logcat = true)
    }

    @Test
    fun dTheDisplayCardSwitchesWriteTheirOwnKeyOnly() {
        val activity = page()
        tap(switchTitled(activity, R.string.app_notifications_auto_display))
        tap(switchTitled(activity, R.string.app_notifications_dnd))
        tap(switchTitled(activity, R.string.app_notifications_hide_codes))
        val s = store
        assertTrue(s.get(SettingKeys.NOTIFICATION_AUTO_DISPLAY))
        assertFalse(s.get(SettingKeys.NOTIFICATION_DND))
        assertFalse(s.get(SettingKeys.NOTIFICATION_MASK_CODES))
        assertFalse("the master was not touched", s.get(SettingKeys.NOTIFICATIONS_ENABLED))
        assertEquals(5, s.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S))
        assertTrue(s.get(SettingKeys.NOTIFICATION_APPS).isEmpty())
    }

    @Test
    fun eAnAppSwitchWritesTheAllowlistAndOffTakesItOut() {
        val activity = page()
        val rows = appRows(activity)
        tap(rows[0])
        tap(rows[1])
        assertEquals(2, store.get(SettingKeys.NOTIFICATION_APPS).size)
        assertTrue(rig.onMain { rows[0].checked && rows[1].checked })
        tap(rows[0])
        assertEquals(1, store.get(SettingKeys.NOTIFICATION_APPS).size)
        assertFalse(rig.onMain { rows[0].checked })
    }

    @Test
    fun fTheDisplayTimeSheetListsThreeValuesAndAPickChangesTheRow() {
        val activity = page()
        tap(timeRow(activity))
        for (s in listOf(3, 5, 10)) assertNotNull("the sheet offers ${s}s", node(seconds(s)))
        assertNull("no other value", node(seconds(4)))
        val chosen = centreY(seconds(5)).toDouble()
        assertEquals("the chosen value 5s is marked, on its own row", chosen, checkedRowCentreY().toDouble(), 2.0)
        assertEquals("one mark only", 1, marks())
        tapNode(seconds(10))
        assertEquals(10, store.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S))
        assertNull("the sheet closed", node(seconds(3)))
        val shown = rig.onMain { rig.page(activity).all<TextView>().any { it.text == seconds(10) } }
        assertTrue("the row shows the new value", shown)
        tap(timeRow(activity))
        val moved = centreY(seconds(10)).toDouble()
        assertEquals("the mark moved to 10s", moved, checkedRowCentreY().toDouble(), 2.0)
        assertEquals("one mark only", 1, marks())
        rig.pressBack()
        assertEquals("Back changes nothing", 10, store.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S))
        assertNull("Back closed the sheet", node(seconds(3)))
    }

    /** The rows of the sheet are checkable choices (the chosen one has the Check, not the word `Selected`). */
    private fun checkedRows(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()

        fun walk(node: AccessibilityNodeInfo) {
            if (node.isCheckable && node.isChecked) found += node
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it) }
        }
        instrumentation.uiAutomation.rootInActiveWindow?.let { walk(it) }
        return found
    }

    private fun checkedRowCentreY(): Int {
        val row = checkNotNull(checkedRows().firstOrNull()) { "no checked row in the window in front" }
        return Rect().also { row.getBoundsInScreen(it) }.centerY()
    }

    private fun marks(): Int = checkedRows().size

    private fun centreY(text: String): Int {
        val node = checkNotNull(node(text)) { "no '$text' in the window in front" }
        return Rect().also { node.getBoundsInScreen(it) }.centerY()
    }

    @Test
    fun gTheMasterAsksFirstAndOnlyAgreeingTurnsItOn() {
        val activity = page()
        val master = switchTitled(activity, R.string.app_notifications_title)
        tap(master)
        assertNotNull("the ask line", node(rig.target.getString(R.string.app_notifications_ask_body)))
        assertFalse("not on before he agreed", store.get(SettingKeys.NOTIFICATIONS_ENABLED))
        assertFalse(rig.onMain { master.checked })
        tapNode(rig.target.getString(R.string.app_dialog_cancel))
        assertFalse("Cancel changes nothing", store.get(SettingKeys.NOTIFICATIONS_ENABLED))
        tap(master)
        tapNode(rig.target.getString(R.string.app_glasses_battery_ok))
        assertTrue("Continue turns it on while the system screen opens", store.get(SettingKeys.NOTIFICATIONS_ENABLED))
        rig.pressBack() // back from the system's notification-access screen, access not given
        rig.settle()
        assertFalse("no access: the master shows off", rig.onMain { master.checked })
        assertFalse("and the setting says off, true to the access", store.get(SettingKeys.NOTIFICATIONS_ENABLED))
        tap(master)
        val ask = rig.target.getString(R.string.app_notifications_ask_body)
        assertNotNull("it asks again, the access is still missing", node(ask))
        tapNode(rig.target.getString(R.string.app_dialog_cancel))
        assertFalse(store.get(SettingKeys.NOTIFICATIONS_ENABLED))
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        private const val SETTINGS_TAB = 3
        private const val THREE = 3
        private const val HOLD_MS = 45_000L
    }
}
