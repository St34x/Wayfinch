// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.DriverHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The msg_id of a notification key: stable per key, never reused (blocks persisted before use, across restarts), in
 * 1..2^30-1, a clock-derived start on an empty store, and no id at all without a store.
 */
class NotificationIdsTest {
    /** The one persisted integer, in memory; a new instance with the old value is an app restart. */
    private class Store(
        var value: Int = 0,
    ) : DriverHooks.MsgIdStore {
        val writes = mutableListOf<Int>()

        override fun read(): Int = value

        override fun write(value: Int) {
            writes += value
            this.value = value
        }
    }

    private val start = 1_000_000L
    private val nowMs = (NotificationIds.CLOCK_START_S + start) * 1000

    private fun ids(store: Store?) = NotificationIds({ store }, { nowMs })

    /** The key map is process-wide: every test uses keys of its own. */
    private fun key(name: String) = "ids-test-$name-${serial.incrementAndGet()}"

    private fun failure(block: () -> Unit): String? =
        assertThrows(IllegalStateException::class.java) { block() }.message

    @AfterEach
    fun reset() {
        DriverHooks.msgIdStore = null
    }

    @Test
    fun `the same key keeps its id and a new key gets the next one`() {
        val ids = ids(Store(500))
        val a = key("a")
        assertEquals(501, ids.forPhoneId(a))
        assertEquals(501, ids.forPhoneId(a))
        assertEquals(502, ids.forPhoneId(key("b")))
        assertEquals(501, ids.forPhoneId(a), "an update is sent with the first id")
    }

    @Test
    fun `an empty key gets a new id every time`() {
        val ids = ids(Store(700))
        assertEquals(listOf(701, 702, 703), List(3) { ids.forPhoneId("") })
    }

    @Test
    fun `a key keeps its id in a second driver instance (a reconnect builds a new driver)`() {
        val store = Store(800)
        val a = key("reconnect")
        val first = ids(store).forPhoneId(a)
        assertEquals(first, ids(store).forPhoneId(a))
        assertEquals(first + 1, ids(store).forPhoneId(key("other")))
    }

    @Test
    fun `a block is written before its first id is issued and every id stays at or under the written value`() {
        val store = Store(1000)
        val ids = ids(store)
        val issued = List(NotificationIds.BLOCK + 1) { ids.forPhoneId("").also { id -> assertTrue(id <= store.value) } }
        assertEquals((1001..1001 + NotificationIds.BLOCK).toList(), issued)
        assertEquals(listOf(1000 + NotificationIds.BLOCK, 1000 + 2 * NotificationIds.BLOCK), store.writes)
    }

    @Test
    fun `after an app restart or a crash the ids go on above the persisted block, none repeats`() {
        val before = Store(2000)
        val ids = ids(before)
        val old = List(3) { ids.forPhoneId(key("before")) }
        val restarted = ids(Store(before.value)) // a new process: same persisted value, nothing in memory
        val next = restarted.forPhoneId("")
        assertEquals(2001 + NotificationIds.BLOCK, next, "the rest of the reserved block is skipped")
        assertTrue(old.none { it == next })
    }

    @Test
    fun `an empty store starts at the seconds since 2026-01-01 UTC`() {
        val store = Store(0)
        assertEquals(start.toInt(), ids(store).forPhoneId(""))
        assertEquals(listOf(start.toInt() + NotificationIds.BLOCK - 1), store.writes)
    }

    @Test
    fun `a clock before 2026 starts at 1, never at 0 or below`() {
        val store = Store(0)
        assertEquals(1, NotificationIds({ store }, { 0L }).forPhoneId(""))
    }

    @Test
    fun `the ids end at 2^30-1, the last block is cut there, and nothing wraps around`() {
        assertEquals((1 shl 30) - 1, NotificationIds.MAX_ID)
        val store = Store(NotificationIds.MAX_ID - 2)
        val ids = ids(store)
        assertEquals(listOf(NotificationIds.MAX_ID - 1, NotificationIds.MAX_ID), List(2) { ids.forPhoneId("") })
        assertEquals(listOf(NotificationIds.MAX_ID), store.writes)
        assertEquals("msg_id_exhausted", failure { ids.forPhoneId("") })
    }

    @Test
    fun `no store, a negative value or a full range issue no id`() {
        assertEquals("msg_id_store_missing", failure { ids(null).forPhoneId("") })
        assertEquals("msg_id_store_invalid", failure { ids(Store(-5)).forPhoneId("") })
        val full = Store(NotificationIds.MAX_ID)
        assertEquals("msg_id_exhausted", failure { ids(full).forPhoneId("") })
        assertEquals(emptyList<Int>(), full.writes)
    }

    @Test
    fun `a failed write issues no id`() {
        val store =
            object : DriverHooks.MsgIdStore {
                override fun read(): Int = 3000

                override fun write(value: Int) = error("disk full")
            }
        assertEquals("disk full", failure { NotificationIds({ store }, { nowMs }).forPhoneId(key("w")) })
        assertEquals(3001, ids(Store(3000)).forPhoneId(key("w2")))
    }

    @Test
    fun `the driver's default reads DriverHooks msgIdStore`() {
        DriverHooks.msgIdStore = Store(41)
        assertEquals(42, NotificationIds().forPhoneId(key("default")))
    }

    @Test
    fun `a removed key leaves the map, its next post gets a new id, other keys keep theirs`() {
        val ids = ids(Store(4000))
        val removed = key("removed")
        val kept = key("kept")
        assertEquals(listOf(4001, 4002), listOf(ids.forPhoneId(removed), ids.forPhoneId(kept)))
        ids.forget(removed)
        assertEquals(4003, ids.forPhoneId(removed), "the old id was issued again")
        assertEquals(4002, ids.forPhoneId(kept))
    }

    @Test
    fun `forget all releases every key and never lowers the persisted value`() {
        val store = Store(5000)
        val ids = ids(store)
        val a = key("all-a")
        val b = key("all-b")
        ids.forPhoneId(a)
        ids.forPhoneId(b)
        val written = store.value
        ids.forgetAll()
        assertEquals(listOf(5003, 5004), listOf(ids.forPhoneId(a), ids.forPhoneId(b)))
        assertEquals(written, store.value)
    }

    @Test
    fun `the hooks issue the driver's id, release one key and all keys, and give no id without a store`() {
        assertEquals(null, DriverHooks.notificationId(key("none")))
        DriverHooks.msgIdStore = Store(6000)
        val a = key("hooks")
        val first = DriverHooks.notificationId(a)
        assertEquals(first, NotificationIds().forPhoneId(a), "the hook and the driver disagree on the id")
        DriverHooks.forgetNotification(a)
        val second = DriverHooks.notificationId(a)
        assertTrue(second != first)
        DriverHooks.forgetNotifications()
        assertTrue(DriverHooks.notificationId(a) != second)
    }

    private companion object {
        val serial = AtomicInteger()
    }
}
