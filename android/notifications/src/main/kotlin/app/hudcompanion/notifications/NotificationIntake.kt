// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingChange
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * The core of the notification path between the listener and the send queue (spec notification-forwarding §4). Every
 * notification the listener hands in passes [NotificationFilter] first; only then are its texts read and turned into
 * fields ([NotificationFields], the code mask when `notifications.mask_codes` is on) and queued. [listenerSwitch]
 * enables (true) or disables (false) the listener component. While the master switch is off, or no app is on, the
 * component is disabled and nothing is kept. Master off, an app switched off, access withdrawn and [revoked] clear the
 * queue and the key map; revocation also wipes `notifications.apps` to none. Items already on the glasses stay there.
 * RAM only: the one write is that wipe. Close it to stop watching the settings. [ownChannels] are the channels of our
 * own app that are a source, enabled by default (the agent replies channel, operator 2026-11-21): with one, the master
 * switch alone enables the listener component, no app needs to be on.
 */
@Suppress("LongParameterList") // reason: the four ports of the core plus the one data set of our own source channels
public class NotificationIntake(
    private val settings: SettingsStore,
    ownPackage: String,
    private val queue: NotificationSendQueue,
    private val ownChannels: Set<String> = emptySet(),
    private val listenerSwitch: (Boolean) -> Unit,
) : AutoCloseable {
    private val filter = NotificationFilter(settings, ownPackage, ownChannels)
    private val lock = Any()
    private var apps: Set<String> = settings.get(SettingKeys.NOTIFICATION_APPS).toSet()
    private var listening: Boolean? = null
    private val watch = settings.observe(::changed)

    /**
     * The listener component follows the master switch and the allowlist: on (and at least one app on) enables it;
     * off, or no app on, clears everything and disables it.
     */
    public fun sync() {
        val anyApp = synchronized(lock) { apps.isNotEmpty() } || ownChannels.isNotEmpty()
        if (settings.get(SettingKeys.NOTIFICATIONS_ENABLED) && anyApp) {
            listen(true)
        } else {
            queue.clear()
            listen(false)
        }
    }

    /** Revocation: queue and key map cleared, the listener disabled, `notifications.apps` wiped to none. */
    public fun revoked() {
        queue.clear()
        listen(false)
        settings.set(SettingKeys.NOTIFICATION_APPS, emptyList())
    }

    /** One posted notification: the filter first; [text] is read only when it passes. */
    internal fun posted(
        meta: NotificationMeta,
        text: () -> PostedText,
    ) {
        val reason = filter.drop(meta)
        if (reason != null) {
            queue.dropped(reason)
            return
        }
        val mask = settings.get(SettingKeys.NOTIFICATION_MASK_CODES)
        queue.offer(NotificationFields.build(meta, text(), mask))
    }

    /** Android removed the notification with [key]. */
    internal fun removed(key: String) {
        queue.removed(key)
    }

    /**
     * The system unbound the listener. [granted] false = access withdrawn: everything is cleared and the component
     * disabled. True means a transient unbind (an update, memory pressure): the answer says whether to ask for a rebind
     * (only while the master switch is on).
     */
    internal fun disconnected(granted: Boolean): Boolean {
        if (!granted) {
            queue.clear()
            listen(false)
        }
        return granted && settings.get(SettingKeys.NOTIFICATIONS_ENABLED)
    }

    override fun close() {
        watch.close()
    }

    private fun changed(change: SettingChange) {
        when (change.name) {
            SettingKeys.NOTIFICATIONS_ENABLED.name -> sync()
            SettingKeys.NOTIFICATION_APPS.name -> appsChanged()
        }
    }

    /**
     * An app switched off: the queue and the key map are cleared (nothing more of it is sent). The last app off
     * disables the listener component, the first app on (master on) enables it again.
     */
    private fun appsChanged() {
        val now = settings.get(SettingKeys.NOTIFICATION_APPS).toSet()
        val before = synchronized(lock) { apps.also { apps = now } }
        if ((before - now).isNotEmpty()) queue.clear()
        if (before.isEmpty() != now.isEmpty()) sync()
    }

    /** Switches the component only when [on] differs from the last switch (a repeated off is one call). */
    private fun listen(on: Boolean) {
        val changed = synchronized(lock) { (listening != on).also { listening = on } }
        if (changed) listenerSwitch(on)
    }
}
