// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
@file:Suppress("MatchingDeclarationName", "ktlint:standard:filename") // the shim keeps its file name (UPSTREAM.md)

package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.DriverHooks

/**
 * The firmware `msg_id` of a phone notification key. The same key keeps its id (an update replaces its card); a new
 * key, and every empty one, gets an id never issued before, also across driver instances, reconnects, app restarts and
 * crashes, in the range 1..[MAX_ID]. The key map is process-wide and in memory only. Ids are reserved in blocks of
 * [BLOCK] in the one persisted integer of [DriverHooks.msgIdStore]: the last id of a block is written before the
 * first id of it is issued, so a crash skips ids but never repeats one. An empty store (0: a new install or cleared
 * data) starts at the seconds since 2026-01-01 UTC, so new items do not replace older ones still on the glasses.
 * Without a store, or with a value out of range in it, no id is issued and the item fails: a counter that restarted
 * with each launch would hand out ids the glasses still hold.
 */
internal class NotificationIds(
    private val store: () -> DriverHooks.MsgIdStore? = { DriverHooks.msgIdStore },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    fun forPhoneId(phoneId: String): Int =
        synchronized(lock) {
            if (phoneId.isNotEmpty()) ids[phoneId]?.let { return it }
            val id = issue(checkNotNull(store()) { "msg_id_store_missing" })
            if (phoneId.isNotEmpty()) ids[phoneId] = id
            id
        }

    /** Android removed the notification [phoneId]: its entry leaves the map; a new post of that key gets a new id. */
    fun forget(phoneId: String) {
        synchronized(lock) { ids.remove(phoneId) }
    }

    /** Every entry leaves the map (master off, an app off, access withdrawn, revocation). */
    fun forgetAll() {
        synchronized(lock) { ids.clear() }
    }

    private fun issue(store: DriverHooks.MsgIdStore): Int {
        if (store !== blockOwner) {
            blockOwner = store
            next = 1
            end = 0
        }
        if (next > end) reserve(store)
        return next++
    }

    private fun reserve(store: DriverHooks.MsgIdStore) {
        val last = store.read()
        check(last >= 0) { "msg_id_store_invalid" }
        check(last < MAX_ID) { "msg_id_exhausted" }
        val first = if (last == 0) clockStart() else last + 1
        val blockEnd = minOf(first.toLong() + BLOCK - 1, MAX_ID.toLong()).toInt()
        store.write(blockEnd)
        next = first
        end = blockEnd
    }

    private fun clockStart(): Int = (nowMs() / MS_PER_S - CLOCK_START_S).coerceIn(1L, MAX_ID.toLong()).toInt()

    companion object {
        /** The highest msg_id: 2^30 - 1. */
        const val MAX_ID = (1 shl 30) - 1

        /** Ids reserved per write of the store. */
        const val BLOCK = 100

        /** 2026-01-01T00:00:00Z in epoch seconds: the start of the clock-derived first block. */
        const val CLOCK_START_S = 1_767_225_600L

        private const val MS_PER_S = 1000L
        private val lock = Any()
        private val ids = HashMap<String, Int>()
        private var blockOwner: DriverHooks.MsgIdStore? = null
        private var next = 1
        private var end = 0
    }
}
