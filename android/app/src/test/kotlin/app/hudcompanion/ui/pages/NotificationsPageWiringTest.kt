// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.PageStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Where the Notifications page sits and what it may touch: a sub-page of Settings reached by the Settings row, built
 * for the shell, writing only the six `notifications.*` keys of the spec (NF-3's `SettingKeys`), never reaching for the
 * glasses link, and asking with the threat-model line. Source checks in the style of `SettingsAutoTapTest`.
 */
class NotificationsPageWiringTest {
    private val pages = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages")
    private val own =
        listOf("NotificationsModel.kt", "NotificationsPage.kt", "DisplayTimeSheet.kt").map { File(pages, it) }

    @Test
    fun `the page reads and writes only the six settings keys the spec lists`() {
        val key = Regex("SettingKeys\\.([A-Z_]+)")
        val used = own.flatMap { f -> key.findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertEquals(
            setOf(
                "NOTIFICATIONS_ENABLED",
                "NOTIFICATION_APPS",
                "NOTIFICATION_AUTO_DISPLAY",
                "NOTIFICATION_DND",
                "NOTIFICATION_DISPLAY_TIME_S",
                "NOTIFICATION_MASK_CODES",
            ),
            used,
        )
    }

    @Test
    fun `the page never reaches the glasses link, a notification or a pending intent`() {
        val banned = listOf("hudcompanion.glasses", "GlassesControls", "GlassesPort", "LinkChannel", "LinkService")
        val more = listOf("FrameGuard", "StatusBarNotification", "PendingIntent", "RemoteInput", "cancelNotification")
        for (file in own) {
            val text = file.readText()
            for (word in banned + more) assertFalse(word in text, "${file.name} names $word")
        }
    }

    @Test
    fun `the Settings page has a Notifications row that opens the page, and the shell builds it`() {
        val settings = File(pages, "SettingsPage.kt").readText()
        assertTrue("notificationsRow(context, style, store, open)" in settings, "the row is on the page")
        assertTrue("open(PageId.NOTIFICATIONS)" in settings, "the row opens the page")
        val rowSource = settings.substringAfter("private fun notificationsRow")
        assertTrue("NOTIFICATIONS_ENABLED" in rowSource, "with its On / Off")
        val shell = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/ShellActivity.kt").readText()
        assertTrue("PageId.NOTIFICATIONS to { NotificationsPage.build(this, style, ::back) }" in shell)
    }

    @Test
    fun `the page is a sub-page of Settings, Back returns to Settings and the state survives a restart`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.NOTIFICATIONS)
        assertFalse(nav.barShown, "a sub-page has no bottom bar")
        val restored = PageStack.decode(nav.encode())
        assertEquals(PageId.NOTIFICATIONS, restored.top)
        assertEquals(listOf(PageId.SETTINGS, PageId.NOTIFICATIONS), restored.stack(PageId.SETTINGS))
        assertTrue(restored.back())
        assertEquals(PageId.SETTINGS, restored.top)
        assertTrue(restored.barShown)
    }

    @Test
    fun `the Display time sheet lists the values of the setting and the ask carries the threat-model line`() {
        val sheet = File(pages, "DisplayTimeSheet.kt").readText()
        assertTrue("DISPLAY_TIMES_S.map {" in sheet, "one row per value, no list of its own")
        val strings = File(androidRoot, "app/src/main/res/values/strings_notifications.xml").readText()
        val parts =
            listOf(
                "Android lets this app read all notifications",
                "It keeps only the apps you switch on and never sends them anywhere",
            )
        assertTrue(">${parts.joinToString(". ")}.<" in strings)
        val page = File(pages, "NotificationsPage.kt").readText()
        assertEquals(1, Regex("app_notifications_ask_body").findAll(page).count())
        assertTrue("KitSheet(context, style, spec)" in page, "the access ask is the kit's one bottom sheet (DS-25)")
    }

    @Test
    fun `the Display time sheet is data for the kit's bottom sheet and builds no window of its own`() {
        val sheet = File(pages, "DisplayTimeSheet.kt").readText()
        val spec = "KitSheet(" in sheet && "KitSheetSpec(" in sheet && "KitSheetChoices(" in sheet
        assertTrue(spec, "it is a choices spec for the kit sheet")
        val banned = listOf("Dialog(", "GradientDrawable", "setGravity", "ListRow", "ScreenCapture", "KitChoiceSheet")
        for (word in banned) {
            assertFalse(word in sheet, "DisplayTimeSheet.kt builds window or row code itself: $word")
        }
        val kit = File(androidRoot, "shell/src/main/kotlin/app/hudcompanion/shell/kit/KitSheet.kt").readText()
        val sheetFiles = "setGravity(Gravity.BOTTOM)" in kit && "ScreenCapture.secure(this)" in kit
        assertTrue(sheetFiles, "the kit sheet is the one window code")
        val gone = File(androidRoot, "shell/src/main/kotlin/app/hudcompanion/shell/kit/KitChoiceSheet.kt")
        assertFalse(gone.exists(), "the kit has one bottom sheet (DS-25): KitChoiceSheet is gone")
    }

    @Test
    fun `the app icons come from the package manager and stay in memory`() {
        val page = File(pages, "NotificationsPage.kt").readText()
        assertTrue("packageManager.getApplicationIcon(" in page, "the launcher icon of the package manager")
        val toDisk = listOf("FileOutputStream", "openFileOutput", "compress(", "cacheDir", "filesDir", "getExternal")
        for (file in own) {
            val text = file.readText()
            for (word in toDisk) assertFalse(word in text, "${file.name} writes icons to storage: $word")
        }
    }

    @Test
    fun `the master card and the Display card take no icon, only the app rows do`() {
        val page = File(pages, "NotificationsPage.kt").readText()
        val cards = page.substringAfter("private class NotificationsScreen").substringBefore("private fun appsCard")
        assertFalse("icon" in cards.replace(Regex("//.*"), ""), "the master and Display rows are built without an icon")
        assertFalse("KitGlyph" in page, "no kit glyph on the page until the set has bell, display and clock")
        assertTrue("icon = appIcon(" in page.substringAfter("private fun appsCard"), "the app rows keep their icons")
    }

    @Test
    fun `a switch row takes an optional icon that defaults to none and hands it on as the row's icon`() {
        val rows = File(androidRoot, "shell/src/main/kotlin/app/hudcompanion/shell/kit/Rows.kt").readText()
        assertTrue("val icon: Drawable? = null," in rows, "the slot of the row content defaults to none")
        assertTrue("content.icon?.let" in rows, "the slot is the list row's own icon")
        val page = File(pages, "NotificationsPage.kt").readText()
        assertFalse("SwitchRow(" in page, "the page builds its switches as kit list rows (DS-12)")
        val row = "RowContent(title, icon = icon, trailing = RowSwitch())"
        assertTrue(row in page, "a switch row of the page hands its icon on to the row content")
    }

    @Test
    fun `the page settles the master when his window comes back from the system access screen`() {
        val page = File(pages, "NotificationsPage.kt").readText()
        assertTrue("OnWindowFocusChangeListener" in page, "it listens for the window's focus")
        val asks = "masterAfterAccess(model.state().master, accessGranted(context))" in page
        assertTrue(asks, "it asks Android for the access")
        assertTrue("model.setMaster(false)" in page, "and stores the true state")
    }
}
