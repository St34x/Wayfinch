// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.notifications.NotificationRig.Companion.APP
import app.hudcompanion.notifications.NotificationRig.Companion.OWN
import app.hudcompanion.notifications.NotificationRig.Companion.REPLIES
import app.hudcompanion.notifications.NotificationRig.Companion.meta
import app.hudcompanion.notifications.NotificationRig.Companion.text
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationIntakeTest {
    @Test
    fun `master off keeps nothing and disables the listener, on enables it`() {
        val rig = NotificationRig(master = false)
        rig.intake.sync()
        rig.post()
        assertEquals(emptyList<OutgoingNotification>(), rig.sink.sent)
        assertEquals(listOf(false), rig.switches)
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        assertEquals(listOf(false, true), rig.switches)
        rig.post()
        assertEquals(1, rig.sink.sent.size)
    }

    @Test
    fun `master off clears the queue and the key map and nothing more is sent`() {
        val rig = NotificationRig()
        rig.post(meta(key = "k1"))
        rig.post(meta(key = "k2"))
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertEquals(1, rig.sink.forgotAll)
        assertEquals(listOf(false), rig.switches)
        rig.queue.released("k1", null)
        rig.post(meta(key = "k3"))
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key })
    }

    @Test
    fun `an app switched off clears the queue and the key map, the listener stays on`() {
        val rig = NotificationRig(apps = listOf(APP, "org.example.mail"))
        rig.post(meta(key = "k1"))
        rig.post(meta(key = "k2"))
        rig.store.set(SettingKeys.NOTIFICATION_APPS, listOf("org.example.mail", APP, "org.example.news"))
        assertEquals(0, rig.sink.forgotAll, "adding an app cleared the queue")
        rig.store.set(SettingKeys.NOTIFICATION_APPS, listOf(APP))
        assertEquals(1, rig.sink.forgotAll)
        assertEquals(emptyList<Boolean>(), rig.switches)
        rig.queue.released("k1", null)
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key })
    }

    @Test
    fun `the last app switched off disables the listener, the first app on enables it again`() {
        val rig = NotificationRig(apps = listOf(APP))
        rig.intake.sync()
        rig.store.set(SettingKeys.NOTIFICATION_APPS, emptyList())
        rig.post()
        assertEquals(listOf(true, false), rig.switches)
        assertEquals(emptyList<OutgoingNotification>(), rig.sink.sent)
        rig.store.set(SettingKeys.NOTIFICATION_APPS, listOf(APP))
        assertEquals(listOf(true, false, true), rig.switches)
    }

    @Test
    fun `master on with no app on keeps the listener off and a repeated off is one switch`() {
        val rig = NotificationRig(apps = emptyList())
        rig.intake.sync()
        rig.intake.sync()
        rig.intake.revoked()
        assertEquals(listOf(false), rig.switches)
    }

    @Test
    fun `access withdrawn clears everything and disables the listener, a transient unbind asks for a rebind`() {
        val rig = NotificationRig()
        rig.post(meta(key = "k1"))
        assertTrue(rig.intake.disconnected(granted = true))
        assertEquals(0, rig.sink.forgotAll)
        assertFalse(rig.intake.disconnected(granted = false))
        assertEquals(1, rig.sink.forgotAll)
        assertEquals(listOf(false), rig.switches)
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertFalse(rig.intake.disconnected(granted = true), "a rebind was asked with the master off")
    }

    @Test
    fun `revocation clears the queue and the key map, disables the listener and wipes the allowlist`() {
        val rig = NotificationRig()
        rig.post(meta(key = "k1"))
        rig.post(meta(key = "k2"))
        rig.intake.revoked()
        assertEquals(emptyList<String>(), rig.store.get(SettingKeys.NOTIFICATION_APPS))
        assertTrue(rig.sink.forgotAll >= 1)
        assertEquals(listOf(false), rig.switches)
        rig.queue.released("k1", null)
        rig.post(meta(key = "k3"))
        assertEquals(listOf("k1"), rig.sink.sent.map { it.key })
        assertEquals("notif drop reason=app_off", rig.lines.last())
    }

    @Test
    fun `our own app is skipped even when he switched it on, removal reaches the key map`() {
        val rig = NotificationRig(apps = listOf(APP, OWN))
        rig.post(meta(key = "own", packageName = OWN))
        assertEquals("notif drop reason=own", rig.lines.last())
        rig.post(meta(key = "k1"), text())
        rig.intake.removed("k1")
        assertEquals(listOf("k1"), rig.sink.forgotten)
    }

    @Test
    fun `with our reply channel as a source the master alone enables the listener, master off disables it`() {
        val rig = NotificationRig(apps = emptyList(), ownChannels = setOf(REPLIES))
        rig.intake.sync()
        assertEquals(listOf(true), rig.switches)
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertEquals(listOf(true, false), rig.switches)
        rig.post(meta(packageName = OWN).copy(channel = REPLIES))
        assertEquals("notif drop reason=master_off", rig.lines.last())
        assertEquals(emptyList<OutgoingNotification>(), rig.sink.sent)
    }

    @Test
    fun `closing the intake stops it following the settings`() {
        val rig = NotificationRig()
        rig.intake.close()
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertEquals(emptyList<Boolean>(), rig.switches)
    }
}
