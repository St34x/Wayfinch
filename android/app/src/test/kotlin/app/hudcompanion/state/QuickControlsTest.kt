// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** T1.462: the Home glasses controls write the glasses through the port, log each write, and show the real state. */
class QuickControlsTest {
    private class MemoryStorage : SettingsStorage {
        private val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val store = SettingsStore(MemoryStorage(), SettingsLog {})
    private val glasses = FakeGlasses()
    private val lines = mutableListOf<String>()
    private lateinit var quick: QuickRowInputs

    @BeforeEach
    fun wire() {
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        GlassesControls.port = glasses
        GlassesControls.log = { lines += it }
        quick = QuickRowInputs(store)
    }

    @AfterEach
    fun unwire() {
        quick.close()
        GlassesControls.port = null
        GlassesControls.log = {}
        GlassesControls.publish(GlassesSettings.UNKNOWN)
    }

    private fun writes() = glasses.settingsWrites.map { it.kind to it.value }

    @Test
    fun `the slider level goes out on the 0-100 scale with the floor 2 and is logged`() {
        glasses.linkUp()
        assertTrue(quick.setLevel(60))
        assertTrue(quick.setLevel(1))
        assertEquals(listOf("setBrightness" to listOf(60), "setBrightness" to listOf(2)), writes())
        assertEquals(
            listOf("settings: set brightness=60 auto=false sent", "settings: set brightness=2 auto=false sent"),
            lines,
        )
        assertEquals(1, store.get(SettingKeys.BRIGHTNESS))
        assertFalse(store.get(SettingKeys.BRIGHTNESS_AUTO), "a manual level turns Auto off")
        // the glasses keep level 2 now (the write is followed until the next read): the slider shows 2
        assertEquals(QuickRowState(2, auto = false, paused = false, gateOpen = true), quick.state.value)
    }

    @Test
    fun `glasses_brightness_max maps the slider without a code change`() {
        glasses.linkUp()
        store.set(SettingKeys.BRIGHTNESS_MAX, 50)
        quick.setLevel(100)
        quick.setLevel(60)
        quick.setLevel(1)
        assertEquals(listOf(listOf(50), listOf(30), listOf(2)), glasses.settingsWrites.map { it.value })
    }

    @Test
    fun `Auto on and off is the auto frame alone`() {
        glasses.linkUp()
        assertTrue(quick.setAuto(true))
        assertTrue(quick.setAuto(false))
        assertEquals(listOf("setAutoBrightness" to listOf(1), "setAutoBrightness" to listOf(0)), writes())
        assertEquals("settings: set brightness=50 auto=true sent", lines.first())
        assertFalse(store.get(SettingKeys.BRIGHTNESS_AUTO))
    }

    @Test
    fun `Silent mode sends the firmware frame and the phone flag follows it`() {
        glasses.linkUp()
        assertTrue(quick.setSilent(true))
        assertEquals(listOf("setSilent" to listOf(1)), writes())
        assertTrue(store.get(SettingKeys.HUD_PAUSED))
        assertTrue(quick.state.value.paused)
        assertEquals("settings: set silent=true sent", lines.single())
    }

    @Test
    fun `a refused write stores nothing, so the tiles show the state before it`() {
        // no link: the port refuses every settings call (the same path as a gate refusal)
        assertFalse(quick.setLevel(80))
        assertFalse(quick.setAuto(false))
        assertFalse(quick.setSilent(true))
        assertEquals(QuickRowState(50, auto = true, paused = false, gateOpen = true), quick.state.value)
        assertEquals(50, store.get(SettingKeys.BRIGHTNESS))
        assertTrue(lines.all { it.endsWith(" refused") }, "$lines")
        GlassesControls.port = null
        assertFalse(quick.setLevel(80), "no port (a release build): refused too")
    }

    @Test
    fun `what the glasses report wins over the stored values, a later write follows at once`() {
        glasses.linkUp()
        var changes = 0
        quick.onChange = { changes++ }
        GlassesControls.publish(GlassesSettings(level = 100, auto = false, silent = true))
        assertEquals(QuickRowState(100, auto = false, paused = true, gateOpen = true), quick.state.value)
        quick.setSilent(false)
        assertFalse(quick.state.value.paused, "the write shows before the next read")
        store.set(SettingKeys.BRIGHTNESS_MAX, 50)
        assertEquals(100, quick.state.value.level, "the read level 100 is over the max 50: the slider's 100")
        assertTrue(changes >= 3, "a report, a write and a store change each repaint ($changes)")
    }

    @Test
    fun `the position goes to the port as height then distance`() {
        glasses.linkUp()
        assertTrue(GlassesControls.setPosition(6, 2))
        assertEquals(listOf("setPosition" to listOf(6, 2)), writes())
        assertEquals(GlassesSettings(height = 6, distance = 2), GlassesControls.state)
        assertEquals("settings: set height=6 distance=2 sent", lines.single())
        glasses.linkDown()
        assertFalse(GlassesControls.setPosition(1, 1))
    }

    @Test
    fun `the slider scale has the floor 2 and reads a reported level back`() {
        assertEquals(2, BrightnessScale.toGlasses(1, 100))
        assertEquals(100, BrightnessScale.toGlasses(100, 100))
        assertEquals(25, BrightnessScale.toGlasses(60, 42))
        assertEquals(2, BrightnessScale.toGlasses(0, 1), "a max under the floor still sends the floor")
        assertEquals(100, BrightnessScale.toSlider(100, 100))
        assertEquals(100, BrightnessScale.toSlider(50, 50))
        assertEquals(1, BrightnessScale.toSlider(0, 100))
        assertEquals(BrightnessScale.FLOOR, 2)
    }
}
