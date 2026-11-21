// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModuleSettingsTest {
    private val schema =
        ModuleSettingsSchema(
            mapOf(
                "enabled" to ModuleField.Toggle,
                "location" to ModuleField.Choice(listOf("approximate", "city")),
                "radius" to ModuleField.Range(1, 50),
                "city" to ModuleField.Text(8),
                "empty_choice" to ModuleField.Choice(emptyList()),
                "backwards" to ModuleField.Range(5, 1),
                "no_text" to ModuleField.Text(0),
            ),
        )
    private val rig = Rig(schemas = mapOf("weather" to schema))

    @Test
    fun `a module key is refused when the module declares no schema or not that field`() {
        assertEquals(SetOutcome.REFUSED, rig.store.setText("modules.todo.enabled", "true"))
        assertEquals(SetOutcome.REFUSED, rig.store.setText("modules.weather.other", "true"))
        assertEquals(null, rig.store.getText("modules.todo.enabled"))
        assertTrue(rig.storage.values.isEmpty())
    }

    @Test
    fun `a malformed module key name is refused`() {
        listOf("modules.weather", "modules.weather.", "modules..enabled", "modules.Weather.enabled", "modules.w.a.x")
            .forEach { assertEquals(SetOutcome.REFUSED, rig.store.setText(it, "true"), it) }
    }

    @Test
    fun `a field the schema declares with an impossible shape is refused`() {
        listOf("empty_choice", "backwards", "no_text").forEach {
            assertEquals(SetOutcome.REFUSED, rig.store.setText("modules.weather.$it", "1"), it)
        }
    }

    @Test
    fun `each declared field kind validates its value and keeps it over a restart`() {
        assertEquals("false", rig.store.getText("modules.weather.enabled"))
        assertEquals("approximate", rig.store.getText("modules.weather.location"))
        assertEquals("1", rig.store.getText("modules.weather.radius"))
        assertEquals("", rig.store.getText("modules.weather.city"))
        listOf("enabled" to "true", "location" to "city", "radius" to "20", "city" to "Zurich").forEach { (f, v) ->
            assertEquals(SetOutcome.STORED, rig.store.setText("modules.weather.$f", v), f)
        }
        val restarted = Rig(rig.storage, mapOf("weather" to schema))
        assertEquals("true", restarted.store.getText("modules.weather.enabled"))
        assertEquals("city", restarted.store.getText("modules.weather.location"))
        assertEquals("20", restarted.store.getText("modules.weather.radius"))
        assertEquals("Zurich", restarted.store.getText("modules.weather.city"))
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `an out-of-range module value is clamped with one log line`() {
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.radius", "99"))
        assertEquals("50", rig.store.getText("modules.weather.radius"))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.radius", "0"))
        assertEquals("1", rig.store.getText("modules.weather.radius"))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.location", "moon"))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.city", "far too long"))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.city", "two\nlines"))
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.enabled", "maybe"))
        val fields = listOf("radius", "radius", "location", "city", "city", "enabled")
        assertEquals(fields.map { "settings clamped modules.weather.$it" }, rig.log.lines)
    }

    @Test
    fun `a stored module value is not served once its module no longer declares the field`() {
        rig.store.setText("modules.weather.city", "Zurich")
        val gone = Rig(rig.storage)
        assertEquals(null, gone.store.getText("modules.weather.city"))
    }
}
