// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * Where the send queue hands its items: the wiring connects it to the glasses link (`GlassesPort`). [send] gets one
 * item at a time; the next comes only after [NotificationSendQueue.released] for it (the driver's delivery event).
 * [forget] is the removal entry point: Android removed the notification with that key, the wiring releases the key
 * in the driver's id map (`NotificationIds`) and sends nothing to the glasses. [forgetAll] drops every entry. A sink
 * must not throw (an item that cannot go is reported through [NotificationSendQueue.released] with its failure).
 */
public interface NotificationSink {
    public fun send(item: OutgoingNotification)

    public fun forget(key: String)

    public fun forgetAll()
}

/**
 * The send queue (spec notification-forwarding §1), coalesced by notification key: an update replaces its
 * own waiting copy (latest wins, keeps its place). One item at a time goes to [sink], the next only after
 * [released] for the item in flight, so the driver's own channel never holds more than one. Bounded by the
 * notifications Android keeps live, not by a limit of ours: `notifications.queue_max` 0 (default) = none; when set, a
 * new key over it is dropped (`queue_full`). A failed item is dropped with a log line; only an item whose driver
 * session was dead goes once more ([reoffer]). Log lines carry
 * only the `msg_id` [idOf] gives for a key, numbers and fixed words (spec §8). RAM only. Thread-safe.
 */
public class NotificationSendQueue(
    private val sink: NotificationSink,
    private val idOf: (String) -> Int,
    private val settings: SettingsStore,
    private val log: (String) -> Unit,
) {
    private val lock = Any()
    private val waiting = LinkedHashMap<String, OutgoingNotification>()
    private var inFlight: String? = null
    private var inFlightItem: OutgoingNotification? = null
    private var reoffered = false

    /** Queues [item], or replaces the waiting copy of its key; sends at once when nothing is in flight. */
    internal fun offer(item: OutgoingNotification) {
        val line =
            synchronized(lock) {
                val max = settings.get(SettingKeys.NOTIFICATION_QUEUE_MAX)
                when {
                    item.key in waiting -> "notif coalesced msg_id=${idOf(item.key)}".also { waiting[item.key] = item }
                    max > 0 && waiting.size >= max -> "notif drop reason=${token(DropReason.QUEUE_FULL)}"
                    else -> null.also { waiting[item.key] = item }
                }
            }
        line?.let(log)
        pump()
    }

    /** The one log line of a filter drop. */
    internal fun dropped(reason: DropReason) {
        log("notif drop reason=${token(reason)}")
    }

    /**
     * The driver's delivery event for [key]: [failure] null = sent, else one of `ack_timeout`, `needs_reconnect`,
     * `write_rejected`, `gate_deny`, `status_<n>`, `session_dead`, `blocked_app`, `transfer_failed` (anything else is
     * logged as `other`). The next item goes out. An event for a key that is not in flight (after a clear) is ignored.
     */
    public fun released(
        key: String,
        failure: String?,
    ) {
        val id =
            synchronized(lock) {
                if (inFlight != key) return
                inFlight = null
                inFlightItem = null
                idOf(key)
            }
        if (failure == null) {
            log("notif sent msg_id=$id")
        } else {
            log("notif fail msg_id=$id reason=${if (FAILURE.matches(failure)) failure else "other"}")
        }
        pump()
    }

    /**
     * The item in flight for [key] failed with [failure] and may go once more: the first time for this item, [heal]
     * runs (the wiring re-arms the driver's session) and the same item goes to the sink again with one
     * `notif retry` line; any later failure of it is [released] as usual. An event for a key not in flight is ignored.
     */
    public fun reoffer(
        key: String,
        failure: String,
        heal: () -> Unit,
    ) {
        val again =
            synchronized(lock) {
                if (inFlight != key) return
                inFlightItem?.takeUnless { reoffered }?.also { reoffered = true }
            }
        if (again == null) {
            released(key, failure)
            return
        }
        log("notif retry msg_id=${idOf(key)} reason=${if (FAILURE.matches(failure)) failure else "other"}")
        heal()
        sink.send(again)
    }

    /**
     * Android removed the notification with [key]: a waiting copy is dropped (never sent) and the sink forgets the
     * key (the wiring releases it in the driver's id map). Nothing goes to the glasses; an item already in flight is
     * the driver's and ends with its delivery event.
     */
    internal fun removed(key: String) {
        synchronized(lock) { waiting.remove(key) }
        sink.forget(key)
    }

    /** Master off, app off, access withdrawn, revocation: every waiting item and the key map go; nothing in flight. */
    internal fun clear() {
        synchronized(lock) {
            waiting.clear()
            inFlight = null
            inFlightItem = null
        }
        sink.forgetAll()
    }

    private fun pump() {
        val next =
            synchronized(lock) {
                if (inFlight != null) return
                val first = waiting.entries.firstOrNull() ?: return
                waiting.remove(first.key)
                inFlight = first.key
                inFlightItem = first.value
                reoffered = false
                first.value
            }
        log("notif send msg_id=${idOf(next.key)} bytes=${next.bytes} masked=${next.masked}")
        sink.send(next)
    }

    private fun token(reason: DropReason): String = reason.name.lowercase()
}

/** The failure words of the driver's delivery event the fail line may carry (spec §8). */
private val FAILURE =
    Regex(
        "ack_timeout|needs_reconnect|write_rejected|gate_deny|status_[0-9]{1,3}|" +
            "session_dead|blocked_app|transfer_failed",
    )
