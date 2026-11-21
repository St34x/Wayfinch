// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingChange
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Preference files that outlive a "process": [files] is the disk, a new [ContextOf] is a new process over it. */
private class Disk {
    val files = mutableMapOf<String, MutableMap<String, Any?>>()
    val flushes = mutableListOf<String>()
    var committed = true

    /** The listeners of each file, told of each changed key at `apply`/`commit` (Android's one instance per file). */
    val listeners = mutableMapOf<String, MutableList<SharedPreferences.OnSharedPreferenceChangeListener>>()

    fun context(): Context = ContextOf(this)
}

private class ContextOf(
    private val disk: Disk,
) : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences {
        val file = checkNotNull(name)
        val listeners = disk.listeners.getOrPut(file) { mutableListOf() }
        return FileOf(disk, disk.files.getOrPut(file) { mutableMapOf() }, listeners).prefs
    }
}

/** One preference file over [map]; an `apply`/`commit` tells [listeners] of each key whose value changed. */
private class FileOf(
    private val disk: Disk,
    private val map: MutableMap<String, Any?>,
    private val listeners: MutableList<SharedPreferences.OnSharedPreferenceChangeListener>,
) {
    private val loader = javaClass.classLoader
    private val changed = mutableListOf<String>()
    private val editor = editor()
    val prefs: SharedPreferences = prefs()

    private fun put(
        name: String,
        value: Any?,
    ) {
        if (map.put(name, value) != value) changed += name
    }

    private fun flush(how: String) {
        disk.flushes += how
        listeners.toList().forEach { l -> changed.forEach { l.onSharedPreferenceChanged(prefs, it) } }
        changed.clear()
    }

    private fun editor(): SharedPreferences.Editor =
        Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
            when (method.name) {
                "putString" -> put(args[0] as String, args[1])
                "apply", "commit" -> flush(method.name)
                else -> error("unexpected Editor.${method.name}")
            }
            if (method.name == "commit") disk.committed else self
        } as SharedPreferences.Editor

    private fun prefs(): SharedPreferences =
        Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getAll" -> map.toMap()
                "edit" -> editor
                "registerOnSharedPreferenceChangeListener" -> listen(args[0])
                else -> error("unexpected SharedPreferences.${method.name}")
            }
        } as SharedPreferences

    private fun listen(listener: Any?): Any? {
        listeners += listener as SharedPreferences.OnSharedPreferenceChangeListener
        return null
    }
}

class PrefsSettingsStorageTest {
    private val disk = Disk()
    private val lines = mutableListOf<String>()

    private fun store() = SettingsStore(PrefsSettingsStorage(disk.context()), { lines += it })

    @Test
    fun `a fresh install reads nothing`() {
        assertNull(PrefsSettingsStorage(disk.context()).read("display.auto_off_s"))
    }

    @Test
    fun `a written value is in the private file settings and a new process reads it`() {
        PrefsSettingsStorage(disk.context()).write("display.auto_off_s", "30")
        assertEquals(mapOf("display.auto_off_s" to "30"), disk.files.getValue("settings"))
        assertEquals("30", PrefsSettingsStorage(disk.context()).read("display.auto_off_s"))
        assertEquals(listOf("apply"), disk.flushes)
    }

    @Test
    fun `a durable write (the msg_id integer) is a commit that is on disk when it returns, a failed one throws`() {
        PrefsSettingsStorage(disk.context(), durable = true).write("notifications.msg_id_high", "4200")
        assertEquals("4200", PrefsSettingsStorage(disk.context()).read("notifications.msg_id_high"))
        assertEquals(listOf("commit"), disk.flushes)
        disk.committed = false
        assertThrows(IllegalStateException::class.java) {
            PrefsSettingsStorage(disk.context(), durable = true).write("notifications.msg_id_high", "4300")
        }
    }

    @Test
    fun `a following store takes in another store's change as its own change, its own write once`() {
        val changes = mutableListOf<SettingChange>()
        lateinit var path: SettingsStore
        path = SettingsStore(PrefsSettingsStorage(disk.context()) { name, text -> path.setText(name, text) }, { })
        path.observe { changes += it }
        assertEquals(false, path.get(SettingKeys.NOTIFICATIONS_ENABLED))
        val page = store()
        page.set(SettingKeys.NOTIFICATIONS_ENABLED, true)
        assertEquals(true, path.get(SettingKeys.NOTIFICATIONS_ENABLED))
        page.set(SettingKeys.NOTIFICATIONS_ENABLED, false) // back to the default: still a change (his tap off)
        path.set(SettingKeys.NOTIFICATION_APPS, listOf("com.example.chat"))
        val enabled = SettingKeys.NOTIFICATIONS_ENABLED.name
        val apps = SettingChange(SettingKeys.NOTIFICATION_APPS.name, "com.example.chat")
        assertEquals(listOf(SettingChange(enabled, "true"), SettingChange(enabled, "false"), apps), changes)
    }

    @Test
    fun `a name the following store never served is not handed on, so no refused line`() {
        val handed = mutableListOf<String>()
        PrefsSettingsStorage(disk.context()) { name, _ -> handed += name }
        PrefsSettingsStorage(disk.context(), durable = true).write("notifications.msg_id_high", "100")
        store().set(SettingKeys.AUTO_OFF_S, 60)
        assertEquals(emptyList<String>(), handed)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a value of another type under a key reads as absent and the store serves the default`() {
        disk.files.getOrPut("settings") { mutableMapOf() }["display.auto_off_s"] = 30
        assertNull(PrefsSettingsStorage(disk.context()).read("display.auto_off_s"))
        assertEquals(10, store().get(SettingKeys.AUTO_OFF_S))
    }

    @Test
    fun `the store over the preferences keeps every v1 key over a restart and clamps what is out of range`() {
        val before = store()
        assertEquals(SetOutcome.STORED, before.set(SettingKeys.AUTO_OFF_S, 60))
        assertEquals(SetOutcome.STORED, before.setText("dashboard.face_side", "right"))
        assertEquals(SetOutcome.STORED, before.setText("face.slots.dotmatrix", "w1=none"))
        assertEquals(SetOutcome.CLAMPED, before.setText("talk.follow_up_s", "99"))
        assertEquals(SetOutcome.REFUSED, before.setText("display.nope", "1"))
        val after = store()
        assertEquals(60, after.get(SettingKeys.AUTO_OFF_S))
        assertEquals("right", after.getText("dashboard.face_side"))
        assertEquals("w1=none", after.getText("face.slots.dotmatrix"))
        assertEquals(8, after.get(SettingKeys.TALK_FOLLOW_UP_S))
        assertEquals(listOf("settings clamped talk.follow_up_s", "settings refused"), lines)
    }
}
