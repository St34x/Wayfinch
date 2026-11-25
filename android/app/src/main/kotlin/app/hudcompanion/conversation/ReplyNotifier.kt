// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage

/**
 * Where the chat announces an agent reply that completed while it was not looked at (operator 2026-11-21: replies
 * arriving in the app show as a new notification, on the phone and through the notification forwarding on the
 * glasses). [ChatLog] decides which reply: [inFront] says whether an activity of the app is visible now (the chat tab
 * stays attached to its window while the app is in the background, so its own signal alone is not enough); [post]
 * shows one reply.
 */
internal interface ReplyNotice {
    fun inFront(): Boolean

    fun post(message: ChatMessage)
}

/**
 * Our own reply notification on the channel [CHANNEL_ID] ("Assistant replies", default importance: a new message in
 * the shade; the system's switch of this channel turns it off): the agent's label as the title, the start of the
 * reply as the text ([ReplyOneScreen]: only what fits one glasses pop-up screen, the size the setting
 * `notifications.reply_screen_chars`, read at every post; the chat keeps the whole reply; the shade shows one line
 * anyway; the forwarding still cuts to the glasses' byte cap after it). One notification per answer card (its
 * id is the tag), no action and no reply input (the forwarding is read-only, N-H1); a tap opens the launcher screen
 * by the same explicit immutable intent as the link notification. The text is never logged. The forwarding core lists
 * this channel as the one source of our app (`NotificationWiring`).
 */
internal class ReplyNotifier(
    context: Context,
    private val limit: () -> Int = {
        SettingsStore(PrefsSettingsStorage(context), SettingsLog {}).get(SettingKeys.NOTIFICATION_REPLY_SCREEN_CHARS)
    },
    private val visible: () -> Boolean = ::appVisible,
) : ReplyNotice {
    private val app = context.applicationContext

    override fun inFront(): Boolean = EditorFront.front(visible())

    override fun post(message: ChatMessage) {
        val manager = app.getSystemService(NotificationManager::class.java)
        val name = app.getString(R.string.app_assistant_replies_channel)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT))
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        val note =
            Notification
                .Builder(app, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_wayfinch)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentTitle(message.agent ?: message.lane.orEmpty())
                .setContentText(ReplyOneScreen.cut(message.text, limit()))
                .setWhen(message.time)
                .setShowWhen(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(launch?.let { PendingIntent.getActivity(app, 0, it, immutable) })
                .build()
        runCatching { manager.notify(message.id, NOTE_ID, note) } // no permission: the platform drops it
    }

    companion object {
        /** The channel of agent replies; the forwarding's one enabled source of our app. */
        const val CHANNEL_ID = "app_channel_replies"
        private const val NOTE_ID = 1
    }
}

/** An activity of this app is visible (the process is in the foreground, not only its link service). */
private fun appVisible(): Boolean {
    val state = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
    return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
