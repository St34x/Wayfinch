// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.419 edges of the three quick-row keys, written from the task text: defaults, round trip, clamp, unknown names. */
class QuickRowKeyEdgesTest {
    private val brightness = "display.brightness"

    @Test
    fun `an empty storage reads 50, true and false and nothing is written or logged`() {
        val rig = Rig()
        assertEquals(50, rig.store.get(SettingKeys.BRIGHTNESS))
        assertEquals(true, rig.store.get(SettingKeys.BRIGHTNESS_AUTO))
        assertEquals(false, rig.store.get(SettingKeys.HUD_PAUSED))
        assertEquals(0, rig.storage.writes)
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `every level from 1 to 100 reads back as written after a restart, with no log line`() {
        val rig = Rig()
        (1..100).forEach { level ->
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.BRIGHTNESS, level), "$level")
            assertEquals(level, Rig(rig.storage).store.get(SettingKeys.BRIGHTNESS), "$level")
        }
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `the booleans round trip in both directions and survive a restart`() {
        val rig = Rig()
        listOf(false, true, false).forEach { value ->
            rig.store.set(SettingKeys.BRIGHTNESS_AUTO, value)
            rig.store.set(SettingKeys.HUD_PAUSED, !value)
            val restarted = Rig(rig.storage).store
            assertEquals(value, restarted.get(SettingKeys.BRIGHTNESS_AUTO))
            assertEquals(!value, restarted.get(SettingKeys.HUD_PAUSED))
        }
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `the keys do not touch each other`() {
        val rig = Rig()
        rig.store.set(SettingKeys.BRIGHTNESS, 7)
        assertEquals(true, rig.store.get(SettingKeys.BRIGHTNESS_AUTO))
        assertEquals(false, rig.store.get(SettingKeys.HUD_PAUSED))
        rig.store.set(SettingKeys.HUD_PAUSED, true)
        assertEquals(7, rig.store.get(SettingKeys.BRIGHTNESS))
        assertEquals(true, rig.store.get(SettingKeys.BRIGHTNESS_AUTO))
        assertEquals(setOf(brightness, "hud.paused"), rig.storage.values.keys)
    }

    @Test
    fun `an out of range level is stored clamped to the nearer end with exactly one log line per write`() {
        val cases = listOf("0" to 1, "-1" to 1, "-2147483648" to 1, "101" to 100, "2147483648" to 100)
        cases.forEach { (text, level) ->
            val rig = Rig()
            assertEquals(SetOutcome.CLAMPED, rig.store.setText(brightness, text), text)
            assertEquals(level, rig.store.get(SettingKeys.BRIGHTNESS), text)
            assertEquals("$level", rig.storage.values[brightness], "the stored text is the clamped one: $text")
            assertEquals(listOf("settings clamped $brightness"), rig.log.lines, text)
        }
    }

    @Test
    fun `the ends 1 and 100 are not clamped and log nothing`() {
        val rig = Rig()
        assertEquals(SetOutcome.STORED, rig.store.setText(brightness, "1"))
        assertEquals(SetOutcome.STORED, rig.store.setText(brightness, "100"))
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `text that is no number reads as the default 50 with one log line`() {
        listOf("", " ", "ten", "5.5", "0x10", "1e2", "50 ").forEach { text ->
            val rig = Rig()
            rig.store.set(SettingKeys.BRIGHTNESS, 30)
            rig.log.lines.clear()
            assertEquals(SetOutcome.CLAMPED, rig.store.setText(brightness, text), "'$text'")
            assertEquals(50, rig.store.get(SettingKeys.BRIGHTNESS), "'$text'")
            assertEquals(listOf("settings clamped $brightness"), rig.log.lines, "'$text'")
        }
    }

    @Test
    fun `a boolean key refuses nothing but reads any text other than true or false as its default`() {
        listOf("True", "FALSE", "1", "0", "", "yes").forEach { text ->
            val auto = Rig()
            auto.store.set(SettingKeys.BRIGHTNESS_AUTO, false)
            auto.log.lines.clear()
            assertEquals(SetOutcome.CLAMPED, auto.store.setText("display.brightness_auto", text), "'$text'")
            assertEquals(true, auto.store.get(SettingKeys.BRIGHTNESS_AUTO), "'$text'")
            assertEquals(listOf("settings clamped display.brightness_auto"), auto.log.lines, "'$text'")
            val paused = Rig()
            paused.store.set(SettingKeys.HUD_PAUSED, true)
            paused.log.lines.clear()
            assertEquals(SetOutcome.CLAMPED, paused.store.setText("hud.paused", text), "'$text'")
            assertEquals(false, paused.store.get(SettingKeys.HUD_PAUSED), "'$text'")
        }
    }

    @Test
    fun `a stored level outside the range is read clamped, logged once and left untouched in the storage`() {
        val rig = Rig(MemStorage(mutableMapOf(brightness to "0")))
        repeat(5) { assertEquals(1, rig.store.get(SettingKeys.BRIGHTNESS)) }
        assertEquals(listOf("settings clamped $brightness"), rig.log.lines)
        assertEquals("0", rig.storage.values[brightness])
        assertEquals(0, rig.storage.writes)
    }

    @Test
    fun `names near the three keys are unknown, refused, stored nowhere and read as null`() {
        val rig = Rig()
        val near =
            listOf(
                "display.auto_brightness",
                "display.brightness_auto ",
                "Display.Brightness",
                "display.brightness.max",
                "display.brightness_",
                "hud.pause",
                "hud.paused.now",
                "HUD.PAUSED",
                "hud",
            )
        near.forEach { name ->
            assertEquals(SetOutcome.REFUSED, rig.store.setText(name, "1"), name)
            assertEquals(null, rig.store.getText(name), name)
        }
        assertTrue(rig.storage.values.isEmpty(), "${rig.storage.values}")
        assertEquals(near.size, rig.log.lines.size)
        assertEquals(setOf("settings refused"), rig.log.lines.toSet())
    }

    @Test
    fun `the key table lists each of the three names once`() {
        val names = SettingKeys.fixed.map { it.name }
        listOf(brightness, "display.brightness_auto", "hud.paused").forEach { name ->
            assertEquals(1, names.count { it == name }, name)
        }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `an observer hears a changed quick-row value once with its canonical text and nothing for a no-op write`() {
        val rig = Rig()
        val heard = mutableListOf<SettingChange>()
        rig.store.observe { heard += it }
        rig.store.set(SettingKeys.BRIGHTNESS, 50)
        rig.store.set(SettingKeys.BRIGHTNESS_AUTO, true)
        rig.store.set(SettingKeys.HUD_PAUSED, false)
        assertEquals(emptyList<SettingChange>(), heard, "the defaults written on a fresh store change nothing")
        rig.store.set(SettingKeys.HUD_PAUSED, true)
        rig.store.set(SettingKeys.HUD_PAUSED, true)
        rig.store.setText(brightness, "250")
        rig.store.setText(brightness, "250")
        assertEquals(
            listOf(SettingChange("hud.paused", "true"), SettingChange(brightness, "100")),
            heard,
        )
    }
}
