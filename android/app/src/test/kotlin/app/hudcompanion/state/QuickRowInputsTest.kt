// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.gate.FrameGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** In-memory settings storage that counts its writes (the core test fake is not on the app's test classpath). */
private class CountingStorage : SettingsStorage {
    val values = mutableMapOf<String, String>()
    var writes = 0

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        writes++
        values[name] = text
    }
}

/** T1.419: the quick-row inputs (level, auto, paused, gate) over the settings store, with no way to the glasses. */
class QuickRowInputsTest {
    private val storage = CountingStorage()
    private val lines = mutableListOf<String>()
    private val store = SettingsStore(storage, SettingsLog { lines += it })

    @Test
    fun `AC-2 the gate is open on today's table, which lists 0x09 command 1 since T1462`() {
        assertTrue(GlassesSettingsGate.open(), "today's FrameGuard table")
        assertTrue(GlassesSettingsGate.open(FrameGuard.ALLOWED))
        assertTrue(GlassesSettingsGate.open(mapOf(0x09 to setOf(1, 2))))
        assertTrue(GlassesSettingsGate.open(FrameGuard.ALLOWED + (0x09 to setOf(2, 1))))
    }

    @Test
    fun `AC-2 other rows do not open the gate`() {
        assertFalse(GlassesSettingsGate.open(emptyMap()))
        assertFalse(GlassesSettingsGate.open(mapOf(0x09 to setOf(2))), "command 2 is the read only row")
        assertFalse(GlassesSettingsGate.open(mapOf(0x09 to emptySet())))
        assertFalse(GlassesSettingsGate.open(mapOf(0x80 to setOf(1), 0xE0 to setOf(1))), "command 1 of other services")
        assertFalse(GlassesSettingsGate.open(mapOf(0x0A to setOf(1))), "service 0x0A is not 0x09")
    }

    @Test
    fun `AC-2 the input carries the gate of the table it was given`() {
        assertTrue(QuickRowInputs(store).state.value.gateOpen)
        assertFalse(QuickRowInputs(store, mapOf(0x09 to setOf(2))).state.value.gateOpen)
        assertTrue(QuickRowInputs(store, mapOf(0x09 to setOf(1))).state.value.gateOpen)
    }

    @Test
    fun `AC-1 the inputs read the defaults when nothing is stored`() {
        val state = QuickRowInputs(store).state.value
        assertEquals(QuickRowState(level = 50, auto = true, paused = false, gateOpen = true), state)
        assertTrue(storage.values.isEmpty())
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `AC-1 the inputs follow the stored level and auto, and a clamped level reads clamped`() {
        val inputs = QuickRowInputs(store)
        store.set(SettingKeys.BRIGHTNESS, 80)
        store.set(SettingKeys.BRIGHTNESS_AUTO, false)
        assertEquals(QuickRowState(80, auto = false, paused = false, gateOpen = true), inputs.state.value)
        store.setText("display.brightness", "250")
        assertEquals(100, inputs.state.value.level)
        assertEquals(listOf("settings clamped display.brightness"), lines)
    }

    @Test
    fun `AC-3 setPaused writes hud paused once and the flow emits it`() {
        val inputs = QuickRowInputs(store)
        val seen = mutableListOf<QuickRowState>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        scope.launch { inputs.state.collect { seen += it } }
        inputs.setPaused(true)
        assertEquals(listOf("hud.paused"), storage.values.keys.toList())
        assertEquals("true", storage.values["hud.paused"])
        assertEquals(1, storage.writes, "one write")
        assertEquals(listOf(false, true), seen.map { it.paused })
        inputs.setPaused(true)
        assertEquals(1, storage.writes, "the same value writes nothing more")
        assertEquals(2, seen.size, "and emits nothing more")
        inputs.setPaused(false)
        assertEquals(listOf(false, true, false), seen.map { it.paused })
        scope.cancel()
    }

    @Test
    fun `AC-3 a pause set elsewhere reaches the flow, and a closed input stops following`() {
        val inputs = QuickRowInputs(store)
        store.set(SettingKeys.HUD_PAUSED, true)
        assertTrue(inputs.state.value.paused)
        inputs.close()
        store.set(SettingKeys.HUD_PAUSED, false)
        assertTrue(inputs.state.value.paused, "closed: no more updates")
    }

    @Test
    fun `AC-3 setPaused reaches only the settings store - no glasses type is held`() {
        val fields = QuickRowInputs::class.java.declaredFields.map { it.type.name }
        assertTrue(fields.none { it.startsWith("app.hudcompanion.glasses") || it.contains("Transport") }, "$fields")
        val inputs = QuickRowInputs(store)
        inputs.setPaused(true)
        assertEquals(setOf("hud.paused"), storage.values.keys, "the only write of the call")
    }
}
