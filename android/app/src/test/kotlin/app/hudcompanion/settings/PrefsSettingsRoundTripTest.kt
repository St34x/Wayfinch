// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.hudcompanion.core.settings.ModuleField
import app.hudcompanion.core.settings.ModuleSettingsSchema
import app.hudcompanion.core.settings.SetOutcome
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Preference files kept as plain maps; a new [PrefsContext] over the same [PrefsDisk] is a restart of the process. */
private class PrefsDisk {
    val files = mutableMapOf<String, MutableMap<String, Any?>>()

    fun context(): Context = PrefsContext(this)
}

private class PrefsContext(
    private val disk: PrefsDisk,
) : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences = prefsOver(disk.files.getOrPut(checkNotNull(name)) { mutableMapOf() })

    private fun prefsOver(map: MutableMap<String, Any?>): SharedPreferences {
        val loader = javaClass.classLoader
        val editor =
            Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
                when (method.name) {
                    "putString" -> map[args[0] as String] = args[1]
                    "apply" -> Unit
                    else -> error("unexpected Editor.${method.name}")
                }
                self
            } as SharedPreferences.Editor
        return Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            when (method.name) {
                "getAll" -> map.toMap()
                "edit" -> editor
                else -> error("unexpected SharedPreferences.${method.name}")
            }
        } as SharedPreferences
    }
}

class PrefsSettingsRoundTripTest {
    private val disk = PrefsDisk()
    private val lines = mutableListOf<String>()
    private val schema =
        ModuleSettingsSchema(
            mapOf(
                "enabled" to ModuleField.Toggle,
                "location" to ModuleField.Choice(listOf("approximate", "city")),
                "radius" to ModuleField.Range(1, 50),
                "city" to ModuleField.Text(64),
            ),
        )

    private fun store() =
        SettingsStore(PrefsSettingsStorage(disk.context()), { lines += it }) { id ->
            schema.takeIf { id == "weather" }
        }

    @Test
    fun `values with commas, equals signs, accents and an empty text survive a restart as written`() {
        val values =
            mapOf(
                "dashboard.cards" to "a-card,b-card,c-card",
                "face.slots.user.my-face" to "w1=battery.glasses,w2=none",
                "face.pack" to "user.my-face",
                "modules.weather.city" to "Z\u00fcrich, CH = home \uD83D\uDE00",
                "modules.weather.location" to "city",
                "modules.weather.radius" to "50",
                "modules.weather.enabled" to "true",
            )
        val before = store()
        values.forEach { (name, text) -> assertEquals(SetOutcome.STORED, before.setText(name, text), name) }
        before.setText("dashboard.cards", "")
        val after = store()
        val kept = values.filterKeys { it != "dashboard.cards" }
        kept.forEach { (name, text) -> assertEquals(text, after.getText(name), name) }
        assertEquals(emptyList<String>(), after.get(SettingKeys.DASHBOARD_CARDS))
        assertEquals(setOf("settings"), disk.files.keys)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a damaged preference file serves defaults, logs the keys only and is healed by the next write`() {
        disk.files["settings"] =
            mutableMapOf(
                "display.auto_off_s" to 30,
                "dashboard.face_side" to "up",
                "dashboard.cards" to null,
                "units.metric" to "secret-value",
                "modules.weather.radius" to 99L,
            )
        val damaged = store()
        assertEquals("10", damaged.getText("display.auto_off_s"))
        assertEquals("left", damaged.getText("dashboard.face_side"))
        assertEquals("todo", damaged.getText("dashboard.cards"))
        assertEquals("true", damaged.getText("units.metric"))
        assertEquals("1", damaged.getText("modules.weather.radius"))
        assertEquals(listOf("settings clamped dashboard.face_side", "settings clamped units.metric"), lines)
        assertEquals(SetOutcome.STORED, damaged.setText("display.auto_off_s", "30"))
        assertEquals("30", store().getText("display.auto_off_s"))
        assertTrue(lines.none { it.contains("secret") })
    }

    @Test
    fun `a module value is kept only in the file settings, under its own name`() {
        val written = store()
        written.setText("modules.weather.city", "Bern")
        written.setText("modules.weather.radius", "7")
        assertEquals(
            mapOf("modules.weather.city" to "Bern", "modules.weather.radius" to "7"),
            disk.files.getValue("settings"),
        )
        assertEquals(setOf("settings"), disk.files.keys)
    }
}
