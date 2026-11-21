// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** One preference file `settings` over [map] that counts its flushes; enough for the rename move. */
private class RenameDisk : ContextWrapper(null) {
    val map = mutableMapOf<String, Any?>()
    var flushes = 0

    private val loader = javaClass.classLoader

    private val editor: SharedPreferences.Editor =
        Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
            when (method.name) {
                "putString" -> map[args[0] as String] = args[1]
                "remove" -> map.remove(args[0] as String)
                "apply", "commit" -> flushes++
                else -> error("unexpected Editor.${method.name}")
            }
            if (method.name == "commit") true else self
        } as SharedPreferences.Editor

    private val prefs: SharedPreferences =
        Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            when (method.name) {
                "getAll" -> map.toMap()
                "edit" -> editor
                else -> error("unexpected SharedPreferences.${method.name}")
            }
        } as SharedPreferences

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences {
        check(name == "settings") { "unexpected file $name" }
        return prefs
    }
}

class SettingRenamesTest {
    private val disk = RenameDisk()
    private val old = "link.even_ai_page_beat"
    private val new = SettingKeys.LINK_NATIVE_AI_PAGE_BEAT.name

    private fun store() = SettingsStore(PrefsSettingsStorage(disk), SettingsLog {})

    @Test
    fun `the old page beat key moves to the new name once and is gone after`() {
        disk.map[old] = "false" // his choice, stored by a build before the rename (default is on)
        assertEquals(false, store().get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT))
        assertEquals(mapOf(new to "false"), disk.map)
        assertEquals(1, disk.flushes)
        assertEquals(false, store().get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT)) // a restart: nothing left to move
        assertEquals(1, disk.flushes)
    }

    @Test
    fun `a value under the new name wins and the old name is dropped`() {
        disk.map[old] = "false"
        disk.map[new] = "true"
        assertEquals(true, store().get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT))
        assertEquals(mapOf(new to "true"), disk.map)
    }

    @Test
    fun `nothing stored under the old name writes nothing`() {
        disk.map["display.auto_off_s"] = "30"
        assertEquals(true, store().get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT))
        assertEquals(mapOf("display.auto_off_s" to "30"), disk.map)
        assertEquals(0, disk.flushes)
    }

    @Test
    fun `a value of another type under the old name is left alone and the default is served`() {
        disk.map[old] = 7
        assertEquals(true, store().get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT))
        assertEquals(mapOf<String, Any?>(old to 7), disk.map)
        assertEquals(0, disk.flushes)
    }

    @Test
    fun `every renamed name maps to a known key and no old name is still a key`() {
        val names = store()
        SettingRenames.NAMES.forEach { (from, to) ->
            assertEquals(true, names.getText(to) != null, to)
            assertEquals(null, names.getText(from), from)
        }
    }
}
