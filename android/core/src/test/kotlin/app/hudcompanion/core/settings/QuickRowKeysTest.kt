// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.419-AC-1: the three quick-row keys read their defaults, round-trip, and clamp with one log line. */
class QuickRowKeysTest {
    @Test
    fun `the three keys carry the names and defaults of the design`() {
        assertEquals("display.brightness", SettingKeys.BRIGHTNESS.name)
        assertEquals(50, SettingKeys.BRIGHTNESS.default)
        assertEquals("display.brightness_auto", SettingKeys.BRIGHTNESS_AUTO.name)
        assertEquals(true, SettingKeys.BRIGHTNESS_AUTO.default)
        assertEquals("hud.paused", SettingKeys.HUD_PAUSED.name)
        assertEquals(false, SettingKeys.HUD_PAUSED.default)
        val rig = Rig()
        val names = listOf("display.brightness", "display.brightness_auto", "hud.paused")
        assertEquals(listOf("50", "true", "false"), names.map { rig.store.getText(it) })
    }

    @Test
    fun `every level from 1 to 100 round-trips and survives a restart`() {
        val rig = Rig()
        listOf(1, 2, 50, 99, 100).forEach {
            assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.BRIGHTNESS, it), "$it")
            assertEquals(it, Rig(rig.storage).store.get(SettingKeys.BRIGHTNESS), "$it")
        }
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.BRIGHTNESS_AUTO, false))
        assertEquals(SetOutcome.STORED, rig.store.set(SettingKeys.HUD_PAUSED, true))
        val restarted = Rig(rig.storage).store
        assertEquals(false, restarted.get(SettingKeys.BRIGHTNESS_AUTO))
        assertEquals(true, restarted.get(SettingKeys.HUD_PAUSED))
        assertEquals(emptyList<String>(), rig.log.lines)
    }

    @Test
    fun `a level out of 1 to 100 is clamped to the nearer end with exactly one log line`() {
        listOf("0" to 1, "-5" to 1, "101" to 100, "9999" to 100).forEach { (text, level) ->
            val rig = Rig()
            assertEquals(SetOutcome.CLAMPED, rig.store.setText("display.brightness", text), text)
            assertEquals(level, rig.store.get(SettingKeys.BRIGHTNESS), text)
            assertEquals(listOf("settings clamped display.brightness"), rig.log.lines, text)
        }
    }

    @Test
    fun `malformed text reads as the default with one log line, for all three keys`() {
        val cases = listOf("display.brightness" to "bright", "display.brightness_auto" to "yes", "hud.paused" to "1")
        cases.forEach { (name, text) ->
            val rig = Rig()
            val defaultText = rig.store.getText(name)
            assertEquals(SetOutcome.CLAMPED, rig.store.setText(name, text), name)
            assertEquals(listOf("settings clamped $name"), rig.log.lines, name)
            assertEquals(defaultText, rig.store.getText(name), name)
        }
    }

    @Test
    fun `a stored level that is no longer valid is logged once per text`() {
        val rig = Rig(MemStorage(mutableMapOf("display.brightness" to "500")))
        repeat(3) { assertEquals(100, rig.store.get(SettingKeys.BRIGHTNESS)) }
        assertEquals(listOf("settings clamped display.brightness"), rig.log.lines)
        assertTrue(rig.storage.writes == 0, "reading stores nothing")
    }
}
