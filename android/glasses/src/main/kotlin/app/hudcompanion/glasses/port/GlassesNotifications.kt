// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.core.settings.SettingChange
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.NativeNotificationConfig
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.notifications.NotificationSendQueue
import app.hudcompanion.notifications.NotificationSink
import app.hudcompanion.notifications.OutgoingNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/**
 * The glasses half of the notification path (spec notification-forwarding §4 step 5), one per process: the send
 * queue's [NotificationSink]. [queue] hands one item at a time to the driver of the adapter it is [attach]ed to; the
 * driver's delivery event ([delivered]) releases the next one; a failed transfer is dropped with a log line (no text).
 * A removed key ([forget]) and a cleared queue ([forgetAll]) release the driver's id-map entries. The `msg_id`
 * high-water integer is persisted in [ids] (the one value it writes there, never a notification field).
 *
 * Controls, built only from our settings (`notifications.*`, every argument by name, never a driver default):
 * master on: on his tap off -> on, on each link up and on each change of a Display-card setting while connected,
 * CTRL enable 1 then whitelist off. Master off: nothing, except one CTRL enable 0 when he switches it off while
 * connected; not connected at that tap, the driver's stored config is set off so that no later connect sends one.
 */
@Suppress("TooManyFunctions") // reason: the sink calls, the driver events and the control rules of one path
public class GlassesNotifications(
    private val settings: SettingsStore,
    ids: SettingsStorage,
    private val log: (String) -> Unit,
    private val later: Executor,
) : NotificationSink,
    AutoCloseable {
    /** The send queue of the process (the intake offers to it). */
    public val queue: NotificationSendQueue = NotificationSendQueue(this, ::idOf, settings, log)

    private val lock = Any()
    private var writer: NotificationWriter? = null
    private var connected: () -> Boolean = { false }
    private var driverOn = false
    private var states: Job? = null
    private val watch = settings.observe(::changed)

    init {
        DriverHooks.msgIdStore =
            object : DriverHooks.MsgIdStore {
                override fun read(): Int = ids.read(MSG_ID_KEY)?.toIntOrNull() ?: 0

                override fun write(value: Int) = ids.write(MSG_ID_KEY, value.toString())
            }
    }

    /**
     * Each new adapter, before it connects: its driver takes the items from now on, its delivery events release
     * them, and each of its links that comes up gets the controls while the master is on.
     */
    public fun attach(
        glasses: G2GlassesText,
        scope: CoroutineScope,
    ) {
        val next = glasses.notificationWriter ?: return
        glasses.notices = this
        attach(next) { glasses.state.value == GlassesTextState.CONNECTED }
        val job =
            scope.launch {
                var up = false
                glasses.state.collect { state ->
                    val now = state == GlassesTextState.CONNECTED
                    if (now && !up) linkUp()
                    up = now
                }
            }
        synchronized(lock) {
            states?.cancel()
            states = job
        }
    }

    /** The driver seam behind [attach] (tests use a fake [next]); [isConnected] says whether its link is up. */
    internal fun attach(
        next: NotificationWriter,
        isConnected: () -> Boolean,
    ) {
        synchronized(lock) {
            writer = next
            connected = isConnected
            driverOn = false
        }
    }

    /** A link of the attached adapter came up: the controls while the master is on, nothing while it is off. */
    internal fun linkUp() {
        if (settings.get(SettingKeys.NOTIFICATIONS_ENABLED)) configure(enabled = true)
    }

    /**
     * The driver's delivery event for [key]; anything but `delivered` drops the item with a §8 reason. A dead driver
     * session (`session_dead`) while the link is up and the master is on is healed once per item: the controls go
     * again (the driver restarts its session) and the same item is offered once more.
     */
    internal fun delivered(
        key: String,
        status: String,
        reason: String,
    ) {
        val word = if (status == DELIVERED) null else failure(reason)
        val up = synchronized(lock) { connected() }
        val heal = word == SESSION_DEAD && up && settings.get(SettingKeys.NOTIFICATIONS_ENABLED)
        if (heal) queue.reoffer(key, SESSION_DEAD) { configure(enabled = true) } else queue.released(key, word)
    }

    override fun send(item: OutgoingNotification) {
        val target = synchronized(lock) { writer?.takeIf { connected() } }
        if (target == null) {
            later.execute { queue.released(item.key, NEEDS_RECONNECT) }
            return
        }
        target.send(
            mapOf(
                "notificationId" to item.key,
                "packageName" to item.packageName,
                "title" to item.title,
                "subtitle" to item.subtitle,
                "body" to item.message,
                "timestampMs" to item.postTimeMs,
                "appName" to item.displayName,
                "action" to 0,
            ),
        )
    }

    override fun forget(key: String) {
        DriverHooks.forgetNotification(key)
    }

    override fun forgetAll() {
        DriverHooks.forgetNotifications()
    }

    override fun close() {
        watch.close()
        synchronized(lock) { states?.cancel() }
    }

    private fun idOf(key: String): Int = DriverHooks.notificationId(key) ?: 0

    private fun changed(change: SettingChange) {
        when (change.name) {
            SettingKeys.NOTIFICATIONS_ENABLED.name -> masterChanged()
            in DISPLAY_CARD -> if (settings.get(SettingKeys.NOTIFICATIONS_ENABLED)) configure(enabled = true)
        }
    }

    /** His tap: on sends the controls when connected; off sends one CTRL enable 0 when connected, else nothing. */
    private fun masterChanged() {
        if (settings.get(SettingKeys.NOTIFICATIONS_ENABLED)) {
            configure(enabled = true)
        } else {
            val (up, wasOn) = synchronized(lock) { connected() to driverOn }
            if (up || wasOn) configure(enabled = false, always = true)
        }
    }

    /**
     * Hands the driver the config of our settings while a link is up ([always]: also without one, which the driver
     * stores without sending a frame); one `notif ctrl` line per frame that goes out.
     */
    private fun configure(
        enabled: Boolean,
        always: Boolean = false,
    ) {
        val (target, up) = synchronized(lock) { writer to connected() }
        if (target == null || !(up || always)) return
        val config =
            NativeNotificationConfig(
                enabled = enabled,
                autoDisplay = settings.get(SettingKeys.NOTIFICATION_AUTO_DISPLAY),
                durationSeconds = settings.get(SettingKeys.NOTIFICATION_DISPLAY_TIME_S),
                doNotDisturb = settings.get(SettingKeys.NOTIFICATION_DND),
                blockedApps = emptyList(),
            )
        synchronized(lock) { driverOn = enabled }
        if (up) log(config.line())
        target.configure(config)
    }

    private fun NativeNotificationConfig.line(): String =
        "notif ctrl enable=${bit(enabled)} auto=${bit(autoDisplay)} time=$durationSeconds dnd=${bit(doNotDisturb)}"

    private fun bit(on: Boolean): Int = if (on) 1 else 0

    /** The §8 failure word of a driver reason; any other reason is logged as `other` by the queue. */
    private fun failure(reason: String): String =
        when {
            reason.startsWith(STATUS_PREFIX) -> reason
            reason in RECONNECT_REASONS -> NEEDS_RECONNECT
            else -> FAILURES[reason] ?: reason
        }

    private companion object {
        /** The name of the persisted `msg_id` high-water integer in the settings file (not a setting key). */
        private const val MSG_ID_KEY = "notifications.msg_id_high"
        private const val DELIVERED = "delivered"
        private const val NEEDS_RECONNECT = "needs_reconnect"
        private const val SESSION_DEAD = "session_dead"
        private const val STATUS_PREFIX = "status_"

        private val DISPLAY_CARD =
            setOf(
                SettingKeys.NOTIFICATION_AUTO_DISPLAY.name,
                SettingKeys.NOTIFICATION_DISPLAY_TIME_S.name,
                SettingKeys.NOTIFICATION_DND.name,
            )

        /** Driver reasons that mean the link (or its session) is gone. */
        private val RECONNECT_REASONS =
            setOf(
                NEEDS_RECONNECT,
                "not_connected",
                "connection_changed",
                "session_changed",
                "disabled_or_disconnected",
                "file_service_unavailable",
            )

        /**
         * Driver reasons with a §8 word of their own (the firmware statuses by number, `FileService.statusName`);
         * `queue_full_or_unavailable` and `session_dead` both mean the driver's notification session is not running.
         */
        private val FAILURES =
            mapOf(
                "queue_full_or_unavailable" to SESSION_DEAD,
                SESSION_DEAD to SESSION_DEAD,
                "blocked_app" to "blocked_app",
                "transfer_failed" to "transfer_failed",
                "ack_timeout" to "ack_timeout",
                "ble_write_rejected" to "write_rejected",
                "START_ERR" to "status_1",
                "DATA_CRC_ERR" to "status_2",
                "FLASH_WRITE_ERR" to "status_3",
                "TIMEOUT" to "status_4",
                "NO_RESOURCES" to "status_5",
                "RESULT_CHECK_FAIL" to "status_6",
                "FAIL" to "status_7",
                "CANCEL" to "status_8",
            )
    }
}
