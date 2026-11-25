// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.notifications.NotificationRig.Companion.meta
import app.hudcompanion.notifications.NotificationRig.Companion.text
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NotificationSendQueueTest {
    private val rig = NotificationRig()

    private fun item(
        key: String,
        body: String = "Sample text",
    ) = NotificationFields.build(meta(key = key), text(text = body), maskCodes = true)

    @Test
    fun `one item at a time, the next only after the delivery event of the one in flight`() {
        rig.queue.offer(item("k1"))
        rig.queue.offer(item("k2"))
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key })
        rig.queue.released("k2", null)
        assertEquals(1, rig.sink.sent.size, "an event for a key not in flight released the queue")
        rig.queue.released("k1", null)
        assertEquals(listOf("k1", "k2"), rig.sink.sent.map { it.key })
        rig.queue.released("k2", "ack_timeout")
        assertEquals(2, rig.sink.sent.size, "a failed item was sent again")
    }

    @Test
    fun `an update replaces its waiting copy, latest wins, keeps its place`() {
        rig.queue.offer(item("k0"))
        rig.queue.offer(item("k1", "first"))
        rig.queue.offer(item("k2"))
        rig.queue.offer(item("k1", "second"))
        listOf("k0", "k1", "k2").forEach { rig.queue.released(it, null) }
        assertEquals(listOf("k0", "k1", "k2"), rig.sink.sent.map { it.key })
        assertEquals("second", rig.sink.sent[1].message)
        assertEquals(1, rig.lines.count { it == "notif coalesced msg_id=2" })
    }

    @Test
    fun `a thousand updates of one key while the transfer is blocked leave one queued item, the newest`() {
        rig.queue.offer(item("busy"))
        repeat(1000) { rig.queue.offer(item("k1", "update $it")) }
        rig.queue.released("busy", null)
        rig.queue.released("k1", null)
        assertEquals(listOf("busy", "k1"), rig.sink.sent.map { it.key })
        assertEquals(
            "update 999",
            rig.sink.sent
                .last()
                .message,
        )
    }

    @Test
    fun `fifty keys while the transfer is blocked leave fifty queued items`() {
        rig.queue.offer(item("busy"))
        val keys = (1..50).map { "key$it" }
        keys.forEach { rig.queue.offer(item(it)) }
        (listOf("busy") + keys).forEach { rig.queue.released(it, null) }
        assertEquals(listOf("busy") + keys, rig.sink.sent.map { it.key })
    }

    @Test
    fun `queue max 0 is no limit, a set one drops a new key as queue full`() {
        rig.store.set(SettingKeys.NOTIFICATION_QUEUE_MAX, 2)
        rig.queue.offer(item("busy"))
        listOf("a1", "a2", "a3").forEach { rig.queue.offer(item(it)) }
        rig.queue.offer(item("a1", "update"))
        assertEquals(1, rig.lines.count { it == "notif drop reason=queue_full" })
        listOf("busy", "a1", "a2", "a3").forEach { rig.queue.released(it, null) }
        assertEquals(listOf("busy", "a1", "a2"), rig.sink.sent.map { it.key })
    }

    @Test
    fun `a dead-session failure goes once more after the heal, its second failure is dropped`() {
        var heals = 0
        rig.queue.offer(item("k1"))
        rig.queue.offer(item("k2"))
        rig.queue.reoffer("k1", "session_dead") { heals++ }
        assertEquals(listOf("k1", "k1"), rig.sink.sent.map { it.key })
        rig.queue.reoffer("k1", "session_dead") { heals++ }
        assertEquals(1, heals)
        assertEquals(listOf("k1", "k1", "k2"), rig.sink.sent.map { it.key })
        rig.queue.reoffer("k2", "session_dead") { heals++ }
        rig.queue.released("k2", null)
        assertEquals(2, heals, "the next item gets its own one heal")
        assertEquals(2, rig.lines.count { it.matches(Regex("notif retry msg_id=[0-9]+ reason=session_dead")) })
        assertEquals(1, rig.lines.count { it.matches(Regex("notif fail msg_id=[0-9]+ reason=session_dead")) })
        rig.queue.reoffer("gone", "session_dead") { heals++ }
        assertEquals(2, heals, "an event for a key not in flight healed")
    }

    @Test
    fun `the driver's session and transfer words are fixed tokens of the fail line`() {
        val words = listOf("session_dead", "blocked_app", "transfer_failed", "queue_full_or_unavailable")
        words.forEachIndexed { i, word ->
            rig.queue.offer(item("w$i"))
            rig.queue.released("w$i", word)
        }
        assertEquals(
            listOf("session_dead", "blocked_app", "transfer_failed", "other"),
            rig.lines
                .filter { it.startsWith("notif fail") }
                .map { it.substringAfter("reason=") },
        )
    }

    @Test
    fun `a failed transfer is logged with its reason only and never retried`() {
        rig.queue.offer(item("k1"))
        rig.queue.released("k1", "needs_reconnect")
        rig.queue.offer(item("k22"))
        rig.queue.released("k22", "free text from somewhere")
        assertEquals(listOf("k1", "k22"), rig.sink.sent.map { it.key })
        assertEquals(
            listOf("notif fail msg_id=2 reason=needs_reconnect", "notif fail msg_id=3 reason=other"),
            rig.lines.filter { it.startsWith("notif fail") },
        )
    }

    @Test
    fun `clear drops every waiting item and the key map`() {
        rig.queue.offer(item("k1"))
        rig.queue.offer(item("k2"))
        rig.queue.clear()
        assertEquals(1, rig.sink.forgotAll)
        rig.queue.released("k1", null)
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key })
        rig.queue.offer(item("k3"))
        assertEquals(listOf("k1", "k3"), rig.sink.sent.map { it.key })
    }

    @Test
    fun `removal drops the waiting copy, forgets the key and sends nothing`() {
        rig.queue.offer(item("k1"))
        rig.queue.offer(item("k2"))
        rig.queue.offer(item("k3"))
        val lines = rig.lines.size
        rig.queue.removed("k2")
        assertEquals(listOf("k2"), rig.sink.forgotten)
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key }, "removal sent something")
        assertEquals(lines, rig.lines.size, "removal logged a line")
        rig.queue.released("k1", null)
        assertEquals(listOf("k1", "k3"), rig.sink.sent.map { it.key })
        rig.queue.removed("k3")
        rig.queue.released("k3", null)
        assertEquals(listOf("k2", "k3"), rig.sink.forgotten)
        assertEquals(listOf("k1", "k3"), rig.sink.sent.map { it.key })
    }
}
