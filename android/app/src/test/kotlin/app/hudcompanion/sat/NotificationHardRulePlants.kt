// SPDX-License-Identifier: Apache-2.0
@file:Suppress("DEPRECATION") // reason: the planted car extender is deprecated; it must still be caught

package app.hudcompanion.sat

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationCompat
import java.io.File

/**
 * Planted negatives of the N-H1 rules (never run, only compiled and read as class files): one call, field read or
 * type reference per banned name. [NotificationHardRuleTest] asserts that each one is found.
 */
internal class PlantedNotificationActor : NotificationListenerService() {
    fun act(
        key: String,
        n: Notification,
        intent: Intent,
        p: PendingIntent,
    ): List<Any?> =
        listOf(
            cancelNotification(key),
            cancelNotifications(arrayOf(key)),
            cancelAllNotifications(),
            setNotificationsShown(arrayOf(key)),
            snoozeNotification(key, 1L),
            n.actions?.firstOrNull()?.title,
            n.contentIntent,
            n.deleteIntent,
            n.fullScreenIntent,
            NotificationCompat.getAction(n, 0)?.title,
            NotificationCompat.getActionCount(n),
            Notification.WearableExtender(n).actions,
            NotificationCompat.WearableExtender(n).actions,
            RemoteInput.getResultsFromIntent(intent),
            androidx.core.app.RemoteInput
                .getResultsFromIntent(intent),
            Notification.CarExtender(n).unreadConversation?.replyPendingIntent,
            NotificationCompat.CarExtender(n).unreadConversation?.replyPendingIntent,
            n.bubbleMetadata?.intent,
            n.bubbleMetadata?.deleteIntent,
            NotificationCompat.BubbleMetadata.fromPlatform(n.bubbleMetadata)?.intent,
            p.send(),
        )
}

/** Planted negatives of the string-constant rule: each banned name as a literal (a reflective lookup's input). */
internal object PlantedNotificationNames {
    val names =
        listOf(
            "android.app.Notification\$Action",
            "android/app/Notification\$Action",
            "android.app.Notification.Action",
            "androidx.core.app.NotificationCompat\$Action",
            "android.app.RemoteInput",
            "androidx.core.app.RemoteInput",
            "android.app.PendingIntent",
            "androidx.core.app.PendingIntentCompat",
            "android.app.Notification\$BubbleMetadata",
            "android.app.Notification\$WearableExtender",
            "androidx.core.app.NotificationCompat\$WearableExtender",
            "android.app.Notification\$CarExtender\$UnreadConversation",
            "androidx.core.app.NotificationCompat\$CarExtender\$UnreadConversation",
            "cancelNotification",
            "cancelNotifications",
            "cancelAllNotifications",
            "setNotificationsShown",
            "snoozeNotification",
            "contentIntent",
            "deleteIntent",
            "fullScreenIntent",
            "getAction",
            "getActionCount",
            "getActions",
            "getInvisibleActions",
            "addAction",
            "clearActions",
            "getDeleteIntent",
            "getRemoteInputs",
            "getResultsFromIntent",
            "addResultsToIntent",
            "getReplyPendingIntent",
            "getReadPendingIntent",
            "getRemoteInput",
        )
}

/** Planted negatives of the RAM-only rule: a file, a preference and the network. */
internal object PlantedNotificationStore {
    fun store(
        dir: File,
        context: Context,
    ): List<Any> =
        listOf(
            File(dir, "x").writeText("x"),
            context.getSharedPreferences("x", Context.MODE_PRIVATE).edit(),
            java.net.URI("https://example.com").toURL(),
        )
}
