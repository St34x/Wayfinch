// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Hostile key names: what the store refuses, what it accepts at the edge, and that a name never reaches the log. */
class SettingKeyNamesTest {
    private val schema =
        ModuleSettingsSchema(mapOf("enabled" to ModuleField.Toggle, "city" to ModuleField.Text(64)))
    private val asked = mutableListOf<String>()
    private val storage = MemStorage()
    private val log = LogRecorder()
    private val store =
        SettingsStore(storage, log) {
            asked += it
            schema
        }

    private val unknownNames =
        listOf(
            "",
            " ",
            "display.auto_off_s\u0000",
            "display.auto_off_s\n",
            "DISPLAY.AUTO_OFF_S",
            "display.auto_off_s.",
            "display..auto_off_s",
            "../display.auto_off_s",
            "/etc/passwd",
            "display/auto_off_s",
            "\u00e9.\u00fc",
            "\u202Edisplay.auto_off_s",
            "secret-token-123",
            "face.slots",
            "face.slots.dotmatrix.",
            "modules",
            "modules.",
            "modules.x",
            "x".repeat(100_000),
        )

    @Test
    fun `an unknown name of any shape is refused, stores nothing and never reaches the log`() {
        unknownNames.forEach { name ->
            assertEquals(SetOutcome.REFUSED, store.setText(name, "1"), name.take(40))
            assertEquals(null, store.getText(name), name.take(40))
        }
        assertEquals(List(unknownNames.size) { "settings refused" }, log.lines)
        assertTrue(storage.values.isEmpty())
        assertEquals(0, storage.writes)
    }

    @Test
    fun `a face slots key takes a pack id of 3 to 32 characters, user prefix optional, and no other name`() {
        val valid = listOf("abc", "a-b", "x".repeat(32), "user.abc", "user." + "x".repeat(32), "123")
        valid.forEach { id ->
            assertEquals(SetOutcome.STORED, store.setText("face.slots.$id", "w1=none"), id)
            assertEquals("w1=none", Rig(storage).store.getText("face.slots.$id"), id)
        }
        assertEquals(valid.map { "face.slots.$it" }.toSet(), storage.values.keys)
        val invalid =
            listOf(
                "",
                "ab",
                "a".repeat(33),
                "user.",
                "user.ab",
                "user.user.abc",
                "\u00e9\u00e9\u00e9",
                "\uFF21\uFF22\uFF23",
                "\u0663\u0663\u0663",
                "../../etc",
                "a/b/c",
                "abc\n",
                "ABC",
                " abc",
                "abc ",
                "ab\u0000c",
                "a".repeat(100_000),
            )
        val before = storage.values.toMap()
        invalid.forEach { id ->
            assertEquals(null, SettingKeys.faceSlots(id), id.take(40))
            assertEquals(SetOutcome.REFUSED, store.setText("face.slots.$id", "w1=none"), id.take(40))
        }
        assertEquals(before, storage.values)
        assertEquals(List(invalid.size) { "settings refused" }, log.lines)
    }

    @Test
    fun `a bad slot map is the default with one log line that holds the key and not the text`() {
        val bad =
            listOf(
                "w1",
                "w1=",
                "=none",
                "w1=a,b",
                "w1=none,,w2=none",
                "w1=none,",
                "W1=none",
                "w1=None",
                "toolongslot1=none",
                "w1=" + "k".repeat(33),
                "w1=\u00e9",
                "w1=../x",
                "w1=a=b",
                "w1 = none",
                "w1=none;w2=none",
                "w1=none,w1=none",
            )
        bad.forEach { text ->
            val rig = Rig()
            assertEquals(SetOutcome.CLAMPED, rig.store.setText("face.slots.dotmatrix", text), text)
            assertEquals(emptyMap<String, String>(), rig.store.get(checkNotNull(SettingKeys.faceSlots("dotmatrix"))))
            assertEquals(listOf("settings clamped face.slots.dotmatrix"), rig.log.lines, text)
        }
    }

    @Test
    fun `a module key takes an id of 2 to 32 characters and a field of 1 to 32, and asks for a schema only then`() {
        val id32 = "a" + "b".repeat(31)
        val field32 = "f" + "g".repeat(31)
        val schema32 = ModuleSettingsSchema(mapOf(field32 to ModuleField.Toggle))
        val big = SettingsStore(MemStorage(), LogRecorder()) { if (it == id32) schema32 else schema }
        assertEquals(SetOutcome.STORED, big.setText("modules.ab.enabled", "true"))
        assertEquals(SetOutcome.STORED, big.setText("modules.$id32.$field32", "true"))
        val invalid =
            listOf(
                "modules.a.enabled",
                "modules.${id32}x.enabled",
                "modules.1ab.enabled",
                "modules.-ab.enabled",
                "modules.Ab.enabled",
                "modules.\u00e9-\u00e9.enabled",
                "modules.../x.enabled",
                "modules.a/b.enabled",
                "modules.ab.",
                "modules.ab.1x",
                "modules.ab.Enabled",
                "modules.ab.en-abled",
                "modules.ab.f${"g".repeat(32)}",
                "modules.ab.enabled.extra",
                "modules.ab.enabled\n",
                "modules.ab.\u00e9",
                "modules." + "a".repeat(100_000),
            )
        invalid.forEach { name ->
            assertEquals(SetOutcome.REFUSED, store.setText(name, "true"), name.take(40))
            assertEquals(null, store.getText(name), name.take(40))
        }
        assertTrue(storage.values.isEmpty())
        assertEquals(List(invalid.size) { "settings refused" }, log.lines)
        val idPattern = Regex("[a-z][a-z0-9-]{1,31}")
        assertTrue(asked.all { idPattern.matches(it) }, "the schema lookup is never asked for a malformed id: $asked")
    }

    @Test
    fun `a module text keeps commas and accents, refuses control characters and never logs the value`() {
        val rig = Rig(schemas = mapOf("weather" to schema))
        val kept = listOf("Z\u00fcrich", "Paris, FR", "a=b,c=d", "\uD83D\uDE00 home", "x".repeat(64))
        kept.forEach { city ->
            assertEquals(SetOutcome.STORED, rig.store.setText("modules.weather.city", city), city)
            assertEquals(city, Rig(rig.storage, mapOf("weather" to schema)).store.getText("modules.weather.city"))
        }
        val refused = listOf("a\nb", "a\tb", "a\u0000b", "a\u007Fb", "x".repeat(65))
        refused.forEach { city ->
            assertEquals(SetOutcome.CLAMPED, rig.store.setText("modules.weather.city", city), city.take(20))
            assertEquals("", rig.store.getText("modules.weather.city"))
        }
        assertEquals(List(refused.size) { "settings clamped modules.weather.city" }, rig.log.lines)
    }
}
