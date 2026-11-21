// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.notifications.NotificationRig.Companion.APP
import app.hudcompanion.notifications.NotificationRig.Companion.OWN
import app.hudcompanion.notifications.NotificationRig.Companion.meta
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NotificationFilterTest {
    private fun drop(
        rig: NotificationRig,
        meta: NotificationMeta,
    ) = NotificationFilter(rig.store, OWN).drop(meta)

    @Test
    fun `fresh settings drop every notification as master off`() {
        val fresh = NotificationRig().also { it.storage.values.clear() }
        assertEquals(false, fresh.store.get(SettingKeys.NOTIFICATIONS_ENABLED))
        assertEquals(emptyList<String>(), fresh.store.get(SettingKeys.NOTIFICATION_APPS))
        assertEquals(DropReason.MASTER_OFF, drop(fresh, meta()))
    }

    @Test
    fun `with the master on an app is off until he switches it on`() {
        val rig = NotificationRig(apps = emptyList())
        assertEquals(DropReason.APP_OFF, drop(rig, meta()))
        rig.store.set(SettingKeys.NOTIFICATION_APPS, listOf(APP))
        assertNull(drop(rig, meta()))
        assertEquals(DropReason.APP_OFF, drop(rig, meta(packageName = "org.example.other")))
    }

    @Test
    fun `a package name over 63 UTF-8 bytes is dropped as package too long before any text is read`() {
        val long = "org.example." + "a".repeat(52)
        val edge = "org.example." + "a".repeat(51)
        assertEquals(64, long.toByteArray(Charsets.UTF_8).size)
        val rig = NotificationRig(apps = listOf(long, edge))
        rig.intake.posted(meta(key = "k-long", packageName = long)) { error("text read for a package over the cap") }
        assertEquals(listOf("notif drop reason=package_too_long"), rig.lines)
        assertEquals(emptyList<OutgoingNotification>(), rig.sink.sent)
        assertNull(drop(rig, meta(packageName = edge)))
        assertEquals(DropReason.APP_OFF, drop(NotificationRig(), meta(packageName = long)))
    }

    @Test
    fun `the skips come in the spec order after the master and the allowlist`() {
        val long = "org.example." + "a".repeat(52)
        val rig = NotificationRig(apps = listOf(APP, OWN, long))
        val all = meta().copy(summary = true, ongoing = true, localOnly = true, secret = true)
        assertEquals(DropReason.PACKAGE_TOO_LONG, drop(rig, all.copy(packageName = long)))
        assertEquals(DropReason.SUMMARY, drop(rig, all))
        assertEquals(DropReason.OWN, drop(rig, all.copy(summary = false, packageName = OWN)))
        assertEquals(DropReason.LOCAL_ONLY, drop(rig, all.copy(summary = false)))
        assertEquals(DropReason.SECRET, drop(rig, all.copy(summary = false, localOnly = false)))
        assertEquals(DropReason.ONGOING, drop(rig, all.copy(summary = false, localOnly = false, secret = false)))
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, false)
        assertEquals(DropReason.MASTER_OFF, drop(rig, all))
    }

    @Test
    fun `ongoing and foreground-service notifications pass only with include ongoing`() {
        val rig = NotificationRig()
        val ongoing = meta().copy(ongoing = true)
        assertEquals(DropReason.ONGOING, drop(rig, ongoing))
        rig.store.set(SettingKeys.NOTIFICATION_INCLUDE_ONGOING, true)
        assertNull(drop(rig, ongoing))
    }

    @Test
    fun `no sender or chat check - any notification of an enabled app passes`() {
        val rig = NotificationRig()
        val chat = NotificationRig.text(title = "Bot sender", text = "Card text sample")
        rig.post(text = chat)
        assertEquals(1, rig.sink.sent.size)
        assertEquals(
            "Bot sender",
            rig.sink.sent
                .single()
                .title,
        )
    }

    @Test
    fun `a dropped notification is never read beyond its flags`() {
        val rig = NotificationRig(master = false)
        rig.intake.posted(meta()) { error("text read for a dropped notification") }
        rig.store.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        rig.intake.posted(meta(packageName = "org.example.other")) { error("text read for an app that is off") }
        assertEquals(listOf("notif drop reason=master_off", "notif drop reason=app_off"), rig.lines)
        assertEquals(emptyList<OutgoingNotification>(), rig.sink.sent)
    }
}
