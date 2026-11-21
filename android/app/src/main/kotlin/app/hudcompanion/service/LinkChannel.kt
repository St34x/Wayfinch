// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage

/**
 * The notification channel of the link service (low importance: no sound, no heads-up; decision D1) and the launcher
 * badge it carries. Android fixes a channel's badge flag (and importance) when it is first created, so the setting
 * `notifications.app_icon_badge` picks between two channels of fixed meaning: [ID_QUIET] (no badge, the default) and
 * [ID_BADGE]. A change of the setting makes the running foreground notification move to the other channel first
 * ([LinkService.badgeChanged]) and only then [retire] deletes the one left: the platform refuses to delete a channel
 * a foreground notification still sits on. Two fixed ids, not a new id per change, keep the "categories deleted"
 * count of the system's notification settings at two however often the switch is flipped. [ID_LEGACY] is the one
 * channel of builds before the badge setting (badge on by default); it is deleted once.
 */
internal object LinkChannel {
    /** Badge off (the setting's default). */
    const val ID_QUIET = "app_channel_link_v2"

    /** Badge on. */
    const val ID_BADGE = "app_channel_link_v2_badge"

    /** The channel of the builds before the setting; deleted by [retire]. */
    const val ID_LEGACY = "app_channel_link"

    /** The channel of the setting's value. */
    fun idFor(badge: Boolean): String = if (badge) ID_BADGE else ID_QUIET

    /** Every channel that is not the one of [badge]: the legacy one and the other variant. */
    fun obsolete(badge: Boolean): List<String> = listOf(ID_LEGACY, idFor(!badge))

    /**
     * The settings page's way in after it wrote the setting: hands over to the service, which owns the notification
     * (the shell's pages never name the service: ShellRulesTest).
     */
    fun badgeChanged(context: Context) = LinkService.badgeChanged(context)

    /** The setting's value now (a fresh read of the app's settings file). */
    fun badgeOn(context: Context): Boolean =
        SettingsStore(PrefsSettingsStorage(context), SettingsLog {}).get(SettingKeys.APP_ICON_BADGE)

    /** Creates (idempotent) the channel of the setting's value, low importance; returns its id. */
    fun ensure(context: Context): String {
        val badge = badgeOn(context)
        val name = context.getString(R.string.app_link_channel)
        val channel = NotificationChannel(idFor(badge), name, NotificationManager.IMPORTANCE_LOW)
        channel.setShowBadge(badge)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return channel.id
    }

    /**
     * Deletes the channels that are not the setting's one. A channel a foreground notification still sits on is
     * refused by the platform (a `SecurityException`): it stays and the next call tries again.
     */
    fun retire(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        obsolete(badgeOn(context)).forEach { id ->
            if (manager.getNotificationChannel(id) != null) runCatching { manager.deleteNotificationChannel(id) }
        }
    }
}
