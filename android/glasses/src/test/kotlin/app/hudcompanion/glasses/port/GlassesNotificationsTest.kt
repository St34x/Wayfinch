// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import android.app.Notification
import android.os.Bundle
import android.service.notification.StatusBarNotification
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.glasses.text.FakeAndroid
import app.hudcompanion.notifications.NotificationIntake
import app.hudcompanion.notifications.PhoneNotificationListener
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/** Settings kept in a map (the app keeps them in its private preferences file). */
private class MemoryStorage : SettingsStorage {
    val values = linkedMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/** The driver's notification calls, recorded with the link state at the moment of the call. */
private class RecordingWriter(
    private val up: () -> Boolean,
) : NotificationWriter {
    val configs = CopyOnWriteArrayList<Pair<NativeNotificationConfig, Boolean>>()
    val sent = CopyOnWriteArrayList<Map<String, Any>>()

    override fun configure(config: NativeNotificationConfig) {
        configs += config to up()
    }

    override fun send(notification: Map<String, Any>) {
        sent += notification
    }
}

/** The fake `StatusBarNotification` of one synthetic post (title and text extras only, no flags). */
private fun synthetic(
    key: String,
    packageName: String,
): StatusBarNotification {
    val texts = mapOf(Notification.EXTRA_TITLE to "Synthetic sender", Notification.EXTRA_TEXT to "Synthetic text")
    val reads =
        listOf(
            "getCharSequence(Ljava/lang/String;)Ljava/lang/CharSequence;",
            "getParcelableArray(Ljava/lang/String;Ljava/lang/Class;)[Landroid/os/Parcelable;",
        )
    val extras =
        FakeAndroid.of(Bundle::class.java, reads) { m, args ->
            if (m == "getCharSequence") texts[args[0] as String] else null
        }
    val notification = Notification().apply { this.extras = extras }
    val getters =
        listOf(
            "getKey()Ljava/lang/String;",
            "getPackageName()Ljava/lang/String;",
            "getNotification()Landroid/app/Notification;",
            "getPostTime()J",
        )
    return FakeAndroid.of(StatusBarNotification::class.java, getters) { m, _ ->
        when (m) {
            "getKey" -> key
            "getPackageName" -> packageName
            "getNotification" -> notification
            else -> POST_TIME_MS
        }
    }
}

/** What Android does with one synthetic notification of [packageName]: posted ([removed] false) or removed. */
internal fun postSynthetic(
    key: String,
    packageName: String = SYNTHETIC_APP,
    removed: Boolean = false,
) {
    val sbn = synthetic(key, packageName)
    val listener = PhoneNotificationListener()
    if (removed) listener.onNotificationRemoved(sbn) else listener.onNotificationPosted(sbn)
}

/** The package of the synthetic posts (an app he switched on in the tests). */
internal const val SYNTHETIC_APP = "org.example.chat"

private const val POST_TIME_MS = 1_790_000_000_000L

/**
 * The notification path from the listener through the send queue to the driver's notification calls (a fake driver):
 * what reaches the driver for each tap, connect, settings change and post, and what the delivery events release.
 */
class GlassesNotificationsTest {
    private val settings = SettingsStore(MemoryStorage(), { })
    private val ids = MemoryStorage()
    private val lines = CopyOnWriteArrayList<String>()
    private val switches = CopyOnWriteArrayList<Boolean>()
    private var connected = false
    private val writer = RecordingWriter { connected }
    private val notifications = GlassesNotifications(settings, ids, { lines += it }, Executor { it.run() })
    private val intake = NotificationIntake(settings, "org.example.own", notifications.queue) { switches += it }

    init {
        notifications.attach(writer) { connected }
        PhoneNotificationListener.intake = intake
    }

    @AfterEach
    fun tearDown() {
        intake.close()
        notifications.close()
        PhoneNotificationListener.intake = null
        DriverHooks.msgIdStore = null
    }

    private fun key(name: String) = "0|$SYNTHETIC_APP|$name|null|${serial.incrementAndGet()}"

    private fun ours(enabled: Boolean) =
        NativeNotificationConfig(
            enabled = enabled,
            autoDisplay = false,
            durationSeconds = 5,
            doNotDisturb = true,
            blockedApps = emptyList(),
        )

    private fun on() {
        settings.set(SettingKeys.NOTIFICATION_APPS, listOf(SYNTHETIC_APP))
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
    }

    @Test
    fun `master off with fresh settings - connects, a new adapter and a post reach the driver never`() {
        connected = true
        intake.sync()
        notifications.linkUp()
        notifications.linkUp()
        val next = RecordingWriter { connected }
        notifications.attach(next) { connected }
        notifications.linkUp()
        postSynthetic(key("off"))
        assertEquals(emptyList<Pair<NativeNotificationConfig, Boolean>>(), writer.configs + next.configs)
        assertEquals(emptyList<Map<String, Any>>(), writer.sent + next.sent)
        assertEquals(listOf(false), switches)
        assertEquals(listOf("notif drop reason=master_off"), lines)
    }

    @Test
    fun `master on with fresh settings - his tap sends enable 1, auto 0, time 5, dnd 1 and no blocked app`() {
        connected = true
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        assertEquals(listOf(ours(enabled = true) to true), writer.configs)
        assertEquals(listOf("notif ctrl enable=1 auto=0 time=5 dnd=1"), lines)
    }

    @Test
    fun `master on - each link up and each Display-card change while connected send our controls again`() {
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        assertEquals(0, writer.configs.size, "a tap while not connected sent the controls")
        connected = true
        notifications.linkUp()
        notifications.linkUp()
        settings.set(SettingKeys.NOTIFICATION_AUTO_DISPLAY, true)
        settings.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, 10)
        settings.set(SettingKeys.NOTIFICATION_DND, false)
        val sent = writer.configs.map { it.first }
        assertEquals(listOf(ours(enabled = true), ours(enabled = true)), sent.take(2))
        assertEquals(5, sent.size)
        val last = NativeNotificationConfig(true, autoDisplay = true, durationSeconds = 10, doNotDisturb = false)
        assertEquals(last, sent.last())
    }

    @Test
    fun `a Display-card change while master off or not connected sends nothing`() {
        connected = true
        settings.set(SettingKeys.NOTIFICATION_AUTO_DISPLAY, true)
        connected = false
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        settings.set(SettingKeys.NOTIFICATION_DND, false)
        assertEquals(0, writer.configs.size)
    }

    @Test
    fun `master on to off while connected - exactly one CTRL with enable 0 and our display fields, then nothing`() {
        connected = true
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        notifications.linkUp()
        settings.set(SettingKeys.NOTIFICATION_DND, false)
        assertEquals(listOf(ours(enabled = true) to true, ours(enabled = false) to true), writer.configs)
        assertEquals("notif ctrl enable=0 auto=0 time=5 dnd=1", lines.last())
    }

    @Test
    fun `master off while not connected - no frame, the driver is set off so no later connect sends one`() {
        connected = true
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        connected = false
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        connected = true
        notifications.linkUp()
        assertEquals(listOf(ours(enabled = true) to true, ours(enabled = false) to false), writer.configs)
        assertEquals(1, lines.count { it.startsWith("notif ctrl") }, "a ctrl line for a frame that never went out")
    }

    @Test
    fun `a post goes to the driver as its map with action 0, the next only after the delivery event`() {
        on()
        connected = true
        val first = key("first")
        val second = key("second")
        postSynthetic(first)
        postSynthetic(second)
        assertEquals(
            mapOf(
                "notificationId" to first,
                "packageName" to SYNTHETIC_APP,
                "title" to "Synthetic sender",
                "subtitle" to "",
                "body" to "Synthetic text",
                "timestampMs" to POST_TIME_MS,
                "appName" to SYNTHETIC_APP,
                "action" to 0,
            ),
            writer.sent.single(),
        )
        notifications.delivered(first, "delivered", "")
        assertEquals(listOf(first, second), writer.sent.map { it["notificationId"] })
        assertEquals("notif sent msg_id=${DriverHooks.notificationId(first)}", lines[lines.size - 2])
    }

    @Test
    fun `an update of the waiting key keeps its place and its msg_id, a removal releases the id`() {
        on()
        connected = true
        val busy = key("busy")
        val update = key("update")
        postSynthetic(busy)
        postSynthetic(update)
        val id = DriverHooks.notificationId(update)
        postSynthetic(update)
        assertEquals("notif coalesced msg_id=$id", lines.last())
        notifications.delivered(busy, "delivered", "")
        assertEquals(listOf(busy, update), writer.sent.map { it["notificationId"] })
        postSynthetic(update, removed = true)
        assertTrue(DriverHooks.notificationId(update) != id, "the removed key kept its msg_id")
    }

    @Test
    fun `a failed transfer drops the item with its section 8 word and no text, the next one goes out`() {
        on()
        connected = true
        val cases =
            listOf(
                "delivered" to "" to "notif sent",
                "failed" to "ack_timeout" to "reason=ack_timeout",
                "failed" to "needs_reconnect" to "reason=needs_reconnect",
                "failed" to "ble_write_rejected" to "reason=write_rejected",
                "failed" to "NO_RESOURCES" to "reason=status_5",
                "dropped" to "disabled_or_disconnected" to "reason=needs_reconnect",
                "cancelled" to "session_changed" to "reason=needs_reconnect",
                "failed" to "msg_id_store_missing" to "reason=other",
            )
        cases.forEach { (event, expected) ->
            val k = key("fail")
            postSynthetic(k)
            notifications.delivered(k, event.first, event.second)
            val line = lines.last()
            assertTrue(line.startsWith(expected) || line.endsWith(expected), line)
        }
        assertEquals(cases.size, writer.sent.size)
        assertTrue(lines.none { "Synthetic" in it || SYNTHETIC_APP in it || "|" in it }, "$lines")
    }

    @Test
    fun `with no link up a post is dropped as needs_reconnect and nothing reaches the driver`() {
        on()
        connected = false
        postSynthetic(key("down"))
        assertEquals(emptyList<Map<String, Any>>(), writer.sent)
        assertTrue(lines.last().endsWith("reason=needs_reconnect"), "${lines.last()}")
    }

    @Test
    fun `master off and the last app off clear the queue and the driver's key map and disable the listener`() {
        on()
        connected = true
        val held = key("held")
        postSynthetic(held)
        val id = DriverHooks.notificationId(held)
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertTrue(DriverHooks.notificationId(held) != id, "master off kept the key map")
        settings.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        settings.set(SettingKeys.NOTIFICATION_APPS, emptyList())
        assertEquals(listOf(false, true, false, true, false), switches)
    }

    @Test
    fun `the msg_id high-water integer is the one value written to the settings file, numeric only`() {
        val id = checkNotNull(DriverHooks.notificationId(key("ids")))
        assertEquals(setOf("notifications.msg_id_high"), ids.values.keys)
        val stored = ids.values.getValue("notifications.msg_id_high")
        assertTrue(stored.all(Char::isDigit) && stored.toInt() >= id, stored)
    }

    /**
     * The driver's dead session of the diag of 2026-11-24, played by hand: the controls of the link-up got no answer
     * from the glasses, so the driver refuses the item in flight at once with `queue_full_or_unavailable`.
     */
    private fun refusedAfterDeadLinkUp(): String {
        connected = true
        on()
        notifications.linkUp()
        val first = key("dead")
        postSynthetic(first)
        notifications.delivered(first, "dropped", "queue_full_or_unavailable")
        return first
    }

    @Test
    fun `no controls reply at link-up - the next send re-arms the session and every notification is sent`() {
        val first = refusedAfterDeadLinkUp()
        assertEquals(3, writer.configs.size, "the master tap, the link-up and one re-arm: ${writer.configs}")
        assertEquals(listOf(first, first), writer.sent.map { it["notificationId"] }, "the item was not offered again")
        notifications.delivered(first, "delivered", "")
        val next = key("next")
        postSynthetic(next)
        notifications.delivered(next, "delivered", "")
        assertEquals(2, lines.count { it.startsWith("notif sent ") }, lines.joinToString("\n"))
        assertEquals(0, lines.count { it.startsWith("notif fail ") }, lines.joinToString("\n"))
        assertEquals(1, lines.count { it.matches(Regex("notif retry msg_id=[0-9]+ reason=session_dead")) })
        assertEquals(3, lines.count { it == "notif ctrl enable=1 auto=0 time=5 dnd=1" })
    }

    @Test
    fun `glasses that never answer - each item goes once more after one re-arm, then fails as session_dead`() {
        val first = refusedAfterDeadLinkUp()
        notifications.delivered(first, "dropped", "queue_full_or_unavailable")
        val next = key("next")
        postSynthetic(next)
        repeat(2) { notifications.delivered(next, "dropped", "queue_full_or_unavailable") }
        assertEquals(2, lines.count { it.startsWith("notif retry ") })
        assertEquals(2, lines.count { it.matches(Regex("notif fail msg_id=[0-9]+ reason=session_dead")) })
        assertEquals(4, writer.configs.size, "the master tap, the link-up and one re-arm per item")
        assertEquals(4, writer.sent.size)
        notifications.delivered(key("late"), "dropped", "queue_full_or_unavailable")
        assertEquals(4, writer.configs.size, "an event for a key not in flight re-armed the session")
        connected = false
        assertTrue(lines.none { SYNTHETIC_APP in it || "|" in it }, "$lines")
    }

    private companion object {
        private val serial = AtomicInteger()
    }
}
