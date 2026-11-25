// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore

/** Settings kept in a map (the app keeps them in its private preferences file). */
internal class MapStorage : SettingsStorage {
    val values = linkedMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/** A sink that records what the queue hands it. */
internal class RecordingSink : NotificationSink {
    val sent = mutableListOf<OutgoingNotification>()
    val forgotten = mutableListOf<String>()
    var forgotAll = 0

    override fun send(item: OutgoingNotification) {
        sent += item
    }

    override fun forget(key: String) {
        forgotten += key
    }

    override fun forgetAll() {
        forgotAll++
    }
}

/** One store, sink, queue and intake over synthetic notifications; the listener switch and the log are recorded. */
internal class NotificationRig(
    master: Boolean = true,
    apps: List<String> = listOf(APP),
    ownChannels: Set<String> = emptySet(),
) {
    val storage = MapStorage()
    val store = SettingsStore(storage, { })
    val sink = RecordingSink()
    val lines = mutableListOf<String>()
    val switches = mutableListOf<Boolean>()
    val queue = NotificationSendQueue(sink, { key -> key.length }, store) { lines += it }
    val intake: NotificationIntake

    init {
        store.set(SettingKeys.NOTIFICATIONS_ENABLED, master)
        store.set(SettingKeys.NOTIFICATION_APPS, apps)
        intake = NotificationIntake(store, OWN, queue, ownChannels) { switches += it }
    }

    fun post(
        meta: NotificationMeta = meta(),
        text: PostedText = text(),
    ) = intake.posted(meta) { text }

    companion object {
        const val APP = "org.example.chat"
        const val OWN = "org.example.own"

        /** The one channel of our own app that is a source (the agent replies channel of the app). */
        const val REPLIES = "replies"

        fun meta(
            key: String = "0|$APP|1|null|10001",
            packageName: String = APP,
        ) = NotificationMeta(key, packageName, summary = false, ongoing = false, localOnly = false, secret = false)

        fun text(
            title: String? = "Sample sender",
            text: String? = "Sample text",
        ) = PostedText(
            sender = null,
            title = title,
            conversation = null,
            subText = null,
            latest = null,
            bigText = null,
            text = text,
            appLabel = "Sample app",
            postTimeMs = 1_790_000_000_000L,
        )
    }
}
