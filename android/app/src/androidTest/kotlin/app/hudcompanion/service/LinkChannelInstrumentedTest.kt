// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.kit.allSwitchRows
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.PageId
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
 * NOTIF-1 on the emulator: the link notification's channel shows no launcher badge by default and shows one after the
 * Settings switch App icon badge is on, with the importance low in both states; a running foreground notification
 * moves to the channel of the new value before the old channel is deleted (the platform refuses to delete a channel a
 * foreground notification still sits on). The Background page (SET-1: the switch moved there from the Settings root)
 * is shot in the dark theme (`T1380SHOT notif1-settings`).
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LinkChannelInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val manager = target.getSystemService(NotificationManager::class.java)
    private val store = SettingsStore(PrefsSettingsStorage(target), SettingsLog {})
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun startFromTheDefault() {
        // the platform refuses to delete a channel while a foreground service of an earlier test class sits on it
        releaseTheGlassesHold()
        store.set(SettingKeys.APP_ICON_BADGE, false)
        listOf(
            LinkChannel.ID_LEGACY,
            LinkChannel.ID_QUIET,
            LinkChannel.ID_BADGE,
        ).forEach(manager::deleteNotificationChannel)
    }

    @After
    fun putTheDeviceBack() {
        releaseTheGlassesHold()
        store.set(SettingKeys.APP_ICON_BADGE, false)
        LinkChannel.retire(target)
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /**
     * Releases a hold an earlier test class left and waits until the service is destroyed. The release is sent only
     * while the service runs or the hold is set: to a stopped service it is a fresh start, which posts a
     * `startForeground` on the quiet channel; a channel delete that lands before the system shows it ends the app
     * process ("Bad notification for startForeground"). `active()` is no proof the service is gone (it is empty
     * without POST_NOTIFICATIONS); the running-service list is.
     */
    private fun releaseTheGlassesHold() {
        if (LinkService.glassesHeld || linkServiceRuns()) LinkService.holdForGlasses(target, false)
        waitFor("the service gone") { !LinkService.glassesHeld && !linkServiceRuns() && active() == null }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun linkServiceRuns(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(Int.MAX_VALUE) // every service of the app: no cap on the list
            .any { it.service.className == LinkService::class.java.name }

    private fun built() = LinkService.linkNotification(target, LinkBattery.Reading(connected = true, g2 = 100))

    private fun channelOf(id: String): NotificationChannel? = manager.getNotificationChannel(id)

    private fun active() = manager.activeNotifications.firstOrNull { it.id == LinkService.NOTIFICATION_ID }

    private fun waitFor(
        what: String,
        done: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", done())
    }

    private fun settingsRow(): Pair<ShellActivity, ListRow> {
        val activity = rig.show(Viewport.REFERENCE)
        rig.tapTab(activity, SETTINGS_TAB)
        rig.open(activity, PageId.BACKGROUND) // SET-1: the switch moved from the Settings root to Background
        assertEquals(rig.target.getString(R.string.app_settings_background), rig.title(activity))
        val title = rig.target.getString(R.string.app_settings_app_icon_badge)
        val row = rig.onMain { rig.page(activity).allSwitchRows().single { it.titleView.text.toString() == title } }
        return activity to row
    }

    private fun tap(row: View) {
        rig.pages.tap(row, row.width / row.resources.displayMetrics.density / 2f)
        rig.settle()
    }

    private fun assertQuiet(note: String) {
        val channel = checkNotNull(channelOf(LinkChannel.ID_QUIET)) { note }
        assertFalse(note, channel.canShowBadge())
        assertEquals(note, NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    private fun assertBadge(note: String) {
        val channel = checkNotNull(channelOf(LinkChannel.ID_BADGE)) { note }
        assertTrue(note, channel.canShowBadge())
        assertEquals(note, NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    fun a_theSwitchIsOffByDefaultAndTheChannelShowsNoBadge() {
        manager.createNotificationChannel(
            NotificationChannel(LinkChannel.ID_LEGACY, "Link", NotificationManager.IMPORTANCE_LOW),
        ) // an upgrade: the channel of the builds before the setting
        display.shell("cmd uimode night yes")
        val (activity, row) = settingsRow()
        assertEquals("App icon badge", rig.target.getString(R.string.app_settings_app_icon_badge))
        assertFalse("the switch starts off", rig.onMain { row.checked })
        assertEquals(LinkChannel.ID_QUIET, built().channelId)
        assertQuiet("a fresh install or upgrade shows no badge")
        LinkChannel.retire(target)
        assertNull("the legacy channel is deleted once", channelOf(LinkChannel.ID_LEGACY))
        harness.inspect(activity, "notif1-settings", Viewport.REFERENCE, logcat = true)
    }

    @Test
    fun b_tappingTheRowTurnsTheBadgeOnAndOffAgainWithoutAReinstall() {
        val (_, row) = settingsRow()
        built()
        assertQuiet("before the first tap")
        tap(row)
        assertTrue("the switch is on after the tap", rig.onMain { row.checked })
        assertTrue("the setting is stored", store.get(SettingKeys.APP_ICON_BADGE))
        assertEquals(LinkChannel.ID_BADGE, built().channelId)
        assertBadge("after the tap on")
        assertNull("the channel left is deleted", channelOf(LinkChannel.ID_QUIET))
        tap(row)
        assertFalse("the setting is stored off again", store.get(SettingKeys.APP_ICON_BADGE))
        assertEquals(LinkChannel.ID_QUIET, built().channelId)
        assertQuiet("after the second tap")
        assertNull("the badge channel is deleted", channelOf(LinkChannel.ID_BADGE))
        tap(row)
        assertEquals(LinkChannel.ID_BADGE, built().channelId)
        assertBadge("after the third tap: a channel deleted before is back with its badge")
    }

    @Test
    fun c_aRunningNotificationMovesToTheNewChannelAndTheOldOneIsDeleted() {
        assertTrue("the service did not start", LinkService.holdForGlasses(target, true))
        waitFor("the notification on the quiet channel") { active()?.notification?.channelId == LinkChannel.ID_QUIET }
        assertNotNull(channelOf(LinkChannel.ID_QUIET))
        store.set(SettingKeys.APP_ICON_BADGE, true)
        LinkService.badgeChanged(target)
        waitFor("the notification on the badge channel") { active()?.notification?.channelId == LinkChannel.ID_BADGE }
        waitFor("the quiet channel deleted") { channelOf(LinkChannel.ID_QUIET) == null }
        assertBadge("the running notification's channel")
        store.set(SettingKeys.APP_ICON_BADGE, false)
        LinkService.badgeChanged(target)
        waitFor("the notification back on the quiet channel") {
            active()?.notification?.channelId ==
                LinkChannel.ID_QUIET
        }
        waitFor("the badge channel deleted") { channelOf(LinkChannel.ID_BADGE) == null }
        assertQuiet("after the switch back")
    }

    private companion object {
        const val SETTINGS_TAB = 3
        const val WAIT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
