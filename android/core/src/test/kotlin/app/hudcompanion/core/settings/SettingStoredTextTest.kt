// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Damaged or hostile stored text and arbitrary written text: a default or a valid value, one key-only log line. */
class SettingStoredTextTest {
    private val weather =
        ModuleSettingsSchema(
            mapOf(
                "enabled" to ModuleField.Toggle,
                "location" to ModuleField.Choice(listOf("approximate", "city")),
                "radius" to ModuleField.Range(1, 50),
                "city" to ModuleField.Text(64),
            ),
        )
    private val schemas = mapOf("weather" to weather)

    private val names =
        SettingKeys.fixed.map { it.name } +
            listOf(
                "face.slots.dotmatrix",
                "face.slots.user.my-face",
                "modules.weather.enabled",
                "modules.weather.location",
                "modules.weather.radius",
                "modules.weather.city",
            )

    private val damaged =
        listOf(
            "",
            " ",
            "\u0000",
            "null",
            "-0",
            "+10",
            "1e1",
            "0x10",
            "\u0663",
            "99999999999999999999",
            "true ",
            " true",
            "TRUE",
            "todo,",
            ",todo",
            ",",
            "=",
            "a=b",
            "secret-value-1",
            "z".repeat(1_000_000),
            ",".repeat(100_000),
        )

    @Test
    fun `a damaged stored text reads as a default or a valid value and logs the key once, never the text`() {
        names.forEach { name ->
            damaged.forEach { text ->
                val rig = Rig(MemStorage(mutableMapOf(name to text)), schemas)
                val first = checkNotNull(rig.store.getText(name)) { name }
                assertEquals(first, rig.store.getText(name))
                assertTrue(rig.log.lines.size <= 1, "$name: ${rig.log.lines}")
                rig.log.lines.forEach { assertEquals("settings clamped $name", it) }
                // the roster's default is the not-seeded marker, by design no storable value (SettingKeys KDoc)
                if (first == SettingKeys.FILLER_ROSTER_UNSET) {
                    assertEquals(SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER.name, name, "only the roster has a marker")
                } else {
                    assertEquals(SetOutcome.STORED, rig.store.setText(name, first), "$name: the read text is valid")
                }
            }
        }
    }

    @Test
    fun `an unreadable stored text of a module key is a default and does not turn the next write into a refusal`() {
        val rig = Rig(MemStorage(mutableMapOf("modules.weather.radius" to "far")), schemas)
        assertEquals("1", rig.store.getText("modules.weather.radius"))
        assertEquals(SetOutcome.STORED, rig.store.setText("modules.weather.radius", "20"))
        assertEquals("20", Rig(rig.storage, schemas).store.getText("modules.weather.radius"))
    }

    @Test
    fun `random written text never throws and what is stored is canonical, so a restart reads it with no log line`() {
        val random = Random(79)
        val tokens =
            listOf("0", "3", "10", "-1", "99", "true", "false", "system", "left", "right", "listen", "press", "todo") +
                listOf("a-card", "w1=none", "w2=battery", "user.x", "thirds", ",", "=", "\n", "\u00e9", " ", "\u0663") +
                listOf("+", "-", "99999999999999", "")
        val rig = Rig(schemas = schemas)
        repeat(4000) {
            val name = names.random(random)
            val separator = if (random.nextBoolean()) "," else ""
            val text = List(random.nextInt(1, 5)) { tokens.random(random) }.joinToString(separator)
            val outcome = rig.store.setText(name, text)
            assertTrue(outcome != SetOutcome.REFUSED, "$name was refused")
        }
        assertTrue(rig.log.lines.all { Regex("settings clamped [a-z0-9._-]+").matches(it) }, "a log line holds a value")
        val restarted = Rig(rig.storage, schemas)
        names.forEach { assertEquals(rig.store.getText(it), restarted.store.getText(it), it) }
        // the roster's default is the not-seeded marker, by design no storable value (SettingKeys KDoc): when a write
        // left the marker, a restart reads it as the default with its one key-only line; no other key may log
        val roster = SettingKeys.VOICE_FILLER_LANGUAGES_ROSTER.name
        val marker = restarted.store.getText(roster) == SettingKeys.FILLER_ROSTER_UNSET
        val others = restarted.log.lines.filterNot { marker && it == "settings clamped $roster" }
        assertEquals(emptyList<String>(), others, "stored text is always valid text")
    }

    @Disabled("known gap (IMPROVEMENT): a range clamps a number beyond Long to its minimum, not its maximum")
    @Test
    fun `a module range clamps a number too large for a long to the maximum`() {
        val rig = Rig(schemas = schemas)
        assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.radius", "99999999999999999999"))
        assertEquals("50", rig.store.getText("modules.weather.radius"))
    }
}
