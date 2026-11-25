// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * The app's one notification listener (Android adapter, thin; pattern of open-g2-hub `G2NotificationListener.kt`,
 * MIT). The manifest declares it disabled; [setEnabled] turns the component on only while the master switch is on. It
 * hands every posted notification to [intake] (set by the app's wiring; none = nothing is kept): first only the key,
 * package and flags for the filter, the texts only when the filter let it through. It reads only the key, package,
 * post time and the notification's flags, visibility and extras (title, text, big text, conversation title,
 * messages); it never acts on a notification (no cancel, snooze, action, reply or intent of any kind).
 */
public class PhoneNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val core = intake ?: return
        val posted = sbn ?: return
        core.posted(meta(posted)) { text(posted) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key ?: return
        intake?.removed(key)
    }

    /** A withdrawn access clears everything; a transient unbind asks to be bound again while the master is on. */
    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val me = ComponentName(this, NAME)
        val granted = getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(me)
        if (intake?.disconnected(granted) == true) runCatching { requestRebind(me) }
    }

    private fun meta(sbn: StatusBarNotification): NotificationMeta {
        val n = sbn.notification
        val flags = n.flags
        return NotificationMeta(
            key = sbn.key,
            packageName = sbn.packageName,
            summary = flags and Notification.FLAG_GROUP_SUMMARY != 0,
            ongoing = flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0,
            localOnly = flags and Notification.FLAG_LOCAL_ONLY != 0,
            secret = n.visibility == Notification.VISIBILITY_SECRET,
            channel = n.channelId,
        )
    }

    private fun text(sbn: StatusBarNotification): PostedText {
        val extras = sbn.notification.extras
        val latest = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)?.lastOrNull()
        return PostedText(
            sender = latest?.getCharSequence(MESSAGE_SENDER)?.toString(),
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            latest = latest?.getCharSequence(MESSAGE_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            appLabel = label(sbn.packageName),
            postTimeMs = sbn.postTime,
        )
    }

    /** The app label; the package name when the app is not visible to us (as open-g2-hub). */
    private fun label(packageName: String): String =
        runCatching {
            val info = packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)

    public companion object {
        /** The class name the manifest rule exempts (`ManifestRules.notificationListener`). */
        public const val NAME: String = "app.hudcompanion.notifications.PhoneNotificationListener"

        /** The process's notification core, set by the app's wiring; null = every notification is ignored. */
        @Volatile
        public var intake: NotificationIntake? = null

        /** Enables or disables the listener component (the manifest declares it disabled). */
        public fun setEnabled(
            context: Context,
            on: Boolean,
        ) {
            val state =
                when (on) {
                    true -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    false -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, NAME),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }

        /** The MessagingStyle message bundle keys (`Notification.MessagingStyle.Message`). */
        private const val MESSAGE_TEXT = "text"
        private const val MESSAGE_SENDER = "sender"
    }
}
