// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private class NotificationsMemory : SettingsStorage {
    val values = mutableMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/**
 * The Notifications page's model on a real [SettingsStore] over memory: the defaults the spec fixes, one switch writes
 * exactly its own key, the allowlist keeps the other entries, a package the store refuses leaves the list as it was,
 * the Display time takes the three values of the sheet and no other, and the Apps list is built from the launcher apps.
 */
class NotificationsModelTest {
    private val storage = NotificationsMemory()
    private val model = NotificationsModel(SettingsStore(storage, SettingsLog {}))

    @Test
    fun `a fresh store shows the master off, no app on, Auto display off, Don't disturb on, 5 s, Hide codes on`() {
        assertEquals(NotificationsState(false, false, true, true, 5, emptySet()), model.state())
        assertTrue(storage.values.isEmpty(), "reading writes nothing")
    }

    @Test
    fun `each switch writes only its own key`() {
        val writes: List<Pair<String, (NotificationsModel) -> Unit>> =
            listOf(
                SettingKeys.NOTIFICATIONS_ENABLED.name to { it.setMaster(true) },
                SettingKeys.NOTIFICATION_AUTO_DISPLAY.name to { it.setAutoDisplay(true) },
                SettingKeys.NOTIFICATION_DND.name to { it.setDnd(false) },
                SettingKeys.NOTIFICATION_MASK_CODES.name to { it.setMaskCodes(false) },
                SettingKeys.NOTIFICATION_DISPLAY_TIME_S.name to { it.setDisplayTime(10) },
                SettingKeys.NOTIFICATION_APPS.name to { it.setApp("com.example.one", true) },
            )
        for ((key, write) in writes) {
            val own = NotificationsMemory()
            write(NotificationsModel(SettingsStore(own, SettingsLog {})))
            assertEquals(setOf(key), own.values.keys, "the write of $key touched another key")
        }
        model.setMaster(true)
        model.setAutoDisplay(true)
        model.setDnd(false)
        model.setMaskCodes(false)
        assertEquals(NotificationsState(true, true, false, false, 5, emptySet()), model.state())
        model.setMaster(false)
        assertFalse(model.state().master)
    }

    @Test
    fun `an app switched on joins the allowlist and one switched off leaves it, the others stay in place`() {
        assertTrue(model.setApp("com.example.one", true))
        assertTrue(model.setApp("com.example.two", true))
        assertTrue(model.setApp("com.example.three", true))
        assertTrue(model.setApp("com.example.one", true))
        assertEquals(
            "com.example.one,com.example.two,com.example.three",
            storage.values[SettingKeys.NOTIFICATION_APPS.name],
            "no duplicate, insertion order",
        )
        assertTrue(model.setApp("com.example.two", false))
        assertEquals(setOf("com.example.one", "com.example.three"), model.state().apps)
        assertTrue(model.setApp("com.example.unknown", false))
        assertEquals("com.example.one,com.example.three", storage.values[SettingKeys.NOTIFICATION_APPS.name])
    }

    @Test
    fun `a package name the store refuses leaves the allowlist as it was and answers false`() {
        model.setApp("com.example.one", true)
        assertFalse(model.setApp("not a package", true))
        assertEquals(setOf("com.example.one"), model.state().apps)
        assertEquals("com.example.one", storage.values[SettingKeys.NOTIFICATION_APPS.name])
    }

    @Test
    fun `Display time takes 3, 5 and 10 seconds and refuses every other value`() {
        assertEquals(listOf(3, 5, 10), DISPLAY_TIMES_S)
        for (seconds in DISPLAY_TIMES_S) {
            assertTrue(model.setDisplayTime(seconds), "$seconds")
            assertEquals(seconds, model.state().displayTimeS)
        }
        val stored = storage.values.toMap()
        for (other in listOf(0, 1, 4, 6, 11, -5)) assertFalse(model.setDisplayTime(other), "$other")
        assertEquals(stored, storage.values, "a refused value writes nothing")
        for (seconds in DISPLAY_TIMES_S) {
            val store = SettingsStore(NotificationsMemory(), SettingsLog {})
            val outcome = store.set(SettingKeys.NOTIFICATION_DISPLAY_TIME_S, seconds)
            assertEquals(SetOutcome.STORED, outcome, "the setting itself takes $seconds")
        }
    }

    @Test
    fun `the Apps card lists launcher apps by label without ours and without a package twice`() {
        val found =
            listOf(
                LauncherApp("com.b.mail", "mail"),
                LauncherApp("app.hudcompanion", "Hermes"),
                LauncherApp("com.a.camera", "Camera"),
                LauncherApp("com.b.mail", "mail"),
                LauncherApp("com.c.amazon", "Amazon Shopping"),
            )
        assertEquals(
            listOf("Amazon Shopping", "Camera", "mail"),
            appsForList(found, "app.hudcompanion").map { it.label },
        )
        assertEquals(emptyList<LauncherApp>(), appsForList(emptyList(), "app.hudcompanion"))
    }

    @Test
    fun `the access ask comes only when the master turns on and Android has not given access`() {
        assertTrue(needsAccessAsk(turningOn = true, granted = false))
        assertFalse(needsAccessAsk(turningOn = true, granted = true))
        assertFalse(needsAccessAsk(turningOn = false, granted = false))
        assertFalse(needsAccessAsk(turningOn = false, granted = true))
    }

    @Test
    fun `after the access screen the master is on only while Android gives the access`() {
        assertFalse(masterAfterAccess(master = true, granted = false), "no access: shown off")
        assertTrue(masterAfterAccess(master = true, granted = true), "access given: stays on")
        assertFalse(masterAfterAccess(master = false, granted = true), "an off master is never turned on")
        assertFalse(masterAfterAccess(master = false, granted = false))
    }

    @Test
    fun `the Display time sheet marks the row of the stored value and none for a value it does not list`() {
        assertEquals(listOf(0, 1, 2), listOf(3, 5, 10).map { displayTimeSelected(it) })
        assertEquals(null, displayTimeSelected(4))
        assertEquals(null, displayTimeSelected(0))
    }
}
