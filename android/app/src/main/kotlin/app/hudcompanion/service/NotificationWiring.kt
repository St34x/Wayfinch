// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import app.hudcompanion.conversation.ReplyNotifier
import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.GlassesNotifications
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.notifications.NotificationIntake
import app.hudcompanion.notifications.PhoneNotificationListener
import app.hudcompanion.settings.PrefsSettingsStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The process wiring of the notification path (spec notification-forwarding §4), built on the first adapter of the
 * process ([GlassesOwner]'s factory, release builds included): the listener's [NotificationIntake] -> the send queue
 * -> [GlassesNotifications] -> the driver of the newest adapter. The listener component follows the settings
 * (`NotificationIntake.sync`); the path's store follows the settings file, so a change written through another
 * store (the phone page's master switch, apps, Display card) reaches its observers; the `msg_id` high-water
 * integer is written durably into the settings file; the
 * revocation's content-wipe step clears the queue, the key map and the allowlist (`NotificationIntake.revoked`). Our
 * own app is a source on the agent replies channel only ([ReplyNotifier.CHANNEL_ID], operator 2026-11-21).
 */
internal object NotificationWiring {
    private var path: GlassesNotifications? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Hands the process's path to [adapter] (main thread, before it connects); builds the path on the first call. */
    @Synchronized
    fun adapterMade(
        app: Context,
        adapter: G2GlassesText,
    ) {
        val notifications = path ?: build(app).also { path = it }
        notifications.attach(adapter, scope)
    }

    private fun build(app: Context): GlassesNotifications {
        // a change the phone page writes through its own store reaches this store's observers (his master tap)
        lateinit var settings: SettingsStore
        val file = PrefsSettingsStorage(app) { name, text -> settings.setText(name, text) }
        settings = SettingsStore(file, SettingsLog {})
        val log = GlassesLines()::line
        val ids = PrefsSettingsStorage(app, durable = true)
        val notifications = GlassesNotifications(settings, ids, log, app.mainExecutor)
        val intake =
            NotificationIntake(settings, app.packageName, notifications.queue, setOf(ReplyNotifier.CHANNEL_ID)) {
                PhoneNotificationListener.setEnabled(app, it)
            }
        PhoneNotificationListener.intake = intake
        intake.sync()
        scope.launch(Dispatchers.IO) { runCatching { registerRevocation(app, intake) } }
        return notifications
    }

    /**
     * Step 5 of the revocation (as the to-do store): registered late, so a revoked flag that is still set wipes here
     * too. `EnrolEntry` runs off the main thread only.
     */
    private fun registerRevocation(
        app: Context,
        intake: NotificationIntake,
    ) {
        val enrol = EnrolEntry.get(app)
        enrol.registerContentWipe(RevocationHook { intake.revoked() })
        if (enrol.revoked()) intake.revoked()
    }
}
