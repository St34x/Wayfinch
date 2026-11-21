// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.app.Dialog
import android.app.NotificationManager
import android.content.Intent
import android.net.ConnectivityManager
import android.provider.Settings
import app.hudcompanion.ui.HomeFeed

/**
 * What Home's banners need from the app around them (T1.383b): Try again as one attempt through the process's
 * in-flight guard, Enrol again (PS-52), the system notification page, and the system's network and notification state.
 */
internal interface BannerHooks {
    /** Try again: one attempt; [done] runs when the slot should be redrawn (at once, and when the attempt ended). */
    fun tryAgain(done: () -> Unit)

    /** An attempt or its floor is running: Try again is disabled (R3-5). */
    fun busy(): Boolean

    /** Enrol again: opens PS-52 (Cancel changes nothing, Continue opens the paste input in re-enrol mode). */
    fun enrolAgain()

    /** The system's notification page of this app (7.1 row 8). */
    fun notificationSettings()

    fun noNetwork(): Boolean

    fun notificationsEnabled(): Boolean

    /** The screen goes: an open PS-52 is dismissed. */
    fun close()
}

/** The shell's hooks: the variant's [HomeFeed] link actions (debug: the Prototype controller; release: none yet). */
internal class ShellBannerHooks(
    private val screen: Activity,
) : BannerHooks {
    private var dialog: Dialog? = null

    override fun tryAgain(done: () -> Unit) = HomeFeed.tryAgain(screen, done)

    override fun busy(): Boolean = HomeFeed.tryBusy()

    override fun enrolAgain() {
        dialog = HomeFeed.enrolAgain(screen)
    }

    override fun notificationSettings() {
        val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        screen.startActivity(page.putExtra(Settings.EXTRA_APP_PACKAGE, screen.packageName))
    }

    override fun noNetwork(): Boolean = screen.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    override fun notificationsEnabled(): Boolean =
        screen.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: true

    override fun close() {
        dialog?.dismiss()
        dialog = null
    }
}
