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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private class CountedStorage : SettingsStorage {
    private val lock = Any()
    val values = mutableMapOf<String, String>()
    var writes = 0

    override fun read(name: String): String? = synchronized(lock) { values[name] }

    override fun write(
        name: String,
        text: String,
    ) {
        synchronized(lock) {
            writes++
            values[name] = text
        }
    }
}

/** T1.419 quick-row inputs, written from the task text: what the three tiles read, what `setPaused` writes. */
class QuickRowInputsFlowTest {
    private val storage = CountedStorage()
    private val lines = mutableListOf<String>()
    private val store = SettingsStore(storage, SettingsLog { synchronized(lines) { lines += it } })
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @AfterEach
    fun stop() = scope.cancel()

    private fun collect(inputs: QuickRowInputs): List<QuickRowState> {
        val seen = mutableListOf<QuickRowState>()
        scope.launch { inputs.state.collect { seen += it } }
        return seen
    }

    @Test
    fun `the first state of an empty store is 50, auto, not paused, gate closed`() {
        val expected = QuickRowState(50, auto = true, paused = false, gateOpen = true)
        assertEquals(expected, QuickRowInputs(store).state.value)
    }

    @Test
    fun `the first state after a restart is what was stored`() {
        store.set(SettingKeys.BRIGHTNESS, 80)
        store.set(SettingKeys.BRIGHTNESS_AUTO, false)
        store.set(SettingKeys.HUD_PAUSED, true)
        val restarted = SettingsStore(storage, SettingsLog { lines += it })
        val expected = QuickRowState(80, auto = false, paused = true, gateOpen = true)
        assertEquals(expected, QuickRowInputs(restarted).state.value)
    }

    @Test
    fun `a stored level of 0 or 500 shows as 1 or 100`() {
        storage.write("display.brightness", "0")
        assertEquals(1, QuickRowInputs(store).state.value.level)
        storage.write("display.brightness", "500")
        assertEquals(100, QuickRowInputs(store).state.value.level)
    }

    @Test
    fun `each key change emits exactly one new state carrying the other fields as they were`() {
        val inputs = QuickRowInputs(store)
        val seen = collect(inputs)
        store.set(SettingKeys.BRIGHTNESS, 10)
        store.set(SettingKeys.BRIGHTNESS_AUTO, false)
        store.set(SettingKeys.HUD_PAUSED, true)
        assertEquals(
            listOf(
                QuickRowState(50, auto = true, paused = false, gateOpen = true),
                QuickRowState(10, auto = true, paused = false, gateOpen = true),
                QuickRowState(10, auto = false, paused = false, gateOpen = true),
                QuickRowState(10, auto = false, paused = true, gateOpen = true),
            ),
            seen,
        )
    }

    @Test
    fun `a refused key, an unrelated key and a no-op write emit nothing`() {
        val inputs = QuickRowInputs(store)
        val seen = collect(inputs)
        store.setText("display.brightness_max", "5")
        store.setText("dashboard.cards", "todo")
        store.set(SettingKeys.BRIGHTNESS, 50)
        inputs.setPaused(false)
        assertEquals(1, seen.size, "$seen")
    }

    @Test
    fun `setPaused true writes hud paused once and emits paused with level and auto kept`() {
        store.set(SettingKeys.BRIGHTNESS, 80)
        store.set(SettingKeys.BRIGHTNESS_AUTO, false)
        val before = storage.writes
        val inputs = QuickRowInputs(store)
        val seen = collect(inputs)
        inputs.setPaused(true)
        assertEquals(before + 1, storage.writes, "exactly one write")
        assertEquals("true", storage.values["hud.paused"])
        assertEquals(QuickRowState(80, auto = false, paused = true, gateOpen = true), inputs.state.value)
        assertEquals(listOf(false, true), seen.map { it.paused })
    }

    @Test
    fun `toggling true false true writes each change once and ends stored as true`() {
        val inputs = QuickRowInputs(store)
        val seen = collect(inputs)
        inputs.setPaused(true)
        inputs.setPaused(false)
        inputs.setPaused(true)
        assertEquals(listOf(false, true, false, true), seen.map { it.paused })
        assertEquals("true", storage.values["hud.paused"])
        assertEquals(3, storage.writes)
        assertTrue(store.get(SettingKeys.HUD_PAUSED))
    }

    @Test
    fun `setPaused false on a fresh store changes nothing the tile can see`() {
        val inputs = QuickRowInputs(store)
        val seen = collect(inputs)
        inputs.setPaused(false)
        assertEquals(1, seen.size)
        assertFalse(inputs.state.value.paused)
        assertFalse(store.get(SettingKeys.HUD_PAUSED))
    }

    @Test
    fun `setPaused writes no key but hud paused`() {
        val inputs = QuickRowInputs(store)
        inputs.setPaused(true)
        inputs.setPaused(false)
        inputs.setPaused(true)
        assertEquals(setOf("hud.paused"), storage.values.keys)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a closed input keeps its last state while the store goes on, and a second close is harmless`() {
        val inputs = QuickRowInputs(store)
        store.set(SettingKeys.BRIGHTNESS, 20)
        inputs.close()
        inputs.close()
        store.set(SettingKeys.BRIGHTNESS, 90)
        inputs.setPaused(true)
        assertEquals(QuickRowState(20, auto = true, paused = false, gateOpen = true), inputs.state.value)
        assertEquals(90, store.get(SettingKeys.BRIGHTNESS))
        assertTrue(store.get(SettingKeys.HUD_PAUSED), "setPaused still writes the store after close")
    }

    @Test
    fun `two inputs over one store follow it independently and closing one leaves the other running`() {
        val first = QuickRowInputs(store)
        val second = QuickRowInputs(store)
        first.close()
        second.setPaused(true)
        assertFalse(first.state.value.paused)
        assertTrue(second.state.value.paused)
    }

    @Test
    fun `the gate follows the table handed to the input, with a level change on top`() {
        val open = QuickRowInputs(store, mapOf(0x09 to setOf(1)))
        store.set(SettingKeys.BRIGHTNESS, 70)
        assertEquals(QuickRowState(70, auto = true, paused = false, gateOpen = true), open.state.value)
        val shut = QuickRowInputs(store, mapOf(0x09 to setOf(2), 0xE0 to setOf(1)))
        assertFalse(shut.state.value.gateOpen)
    }

    @Test
    fun `the gate is true exactly for tables whose 0x09 row lists command 1`() {
        assertTrue(GlassesSettingsGate.open())
        assertEquals(setOf(1, 2), FrameGuard.ALLOWED[0x09], "since T1.462 service 0x09 lists the settings row 1")
        val tables =
            mapOf(
                emptyMap<Int, Set<Int>>() to false,
                mapOf(0x09 to setOf(1)) to true,
                mapOf(0x09 to setOf(0, 1, 2, 3)) to true,
                mapOf(0x09 to setOf(0, 2, 3)) to false,
                mapOf(0x09 to emptySet<Int>()) to false,
                mapOf(0x08 to setOf(1), 0x0A to setOf(1), 0x19 to setOf(1), 0x90 to setOf(1)) to false,
                FrameGuard.ALLOWED + (0x09 to setOf(1)) to true,
                FrameGuard.ALLOWED - 0x09 to false,
                FrameGuard.DENIED_COMMANDS - 0x09 to false,
            )
        tables.forEach { (table, expected) -> assertEquals(expected, GlassesSettingsGate.open(table), "$table") }
    }

    @Test
    fun `the gate agrees with what the real frame guard lets through`() {
        val oneSetting = byteArrayOf(0x08, 0x01, 0x10, 0x01, 0x1A, 0x04, 0x32, 0x02, 0x08, 0x01) // silent on
        assertEquals(FrameGuard().decide(0x09, oneSetting).allowed, GlassesSettingsGate.open())
        assertTrue(FrameGuard().decide(0x09, oneSetting).allowed, "the guard lets one setting through")
        assertFalse(FrameGuard().decide(0x09, byteArrayOf(0x08, 0x01)).allowed, "the bare command stays denied")
    }

    @Test
    fun `the input classes name only the frame guard table and the glasses port, no driver or transport`() {
        val names = listOf("QuickRowInputs", "GlassesSettingsGate", "QuickRowState", "QuickRowInputsKt")
        val refs = mutableSetOf<String>()
        names.forEach { name ->
            val bytes = QuickRowInputs::class.java.getResourceAsStream("$name.class")?.use { it.readBytes() }
            if (name != "QuickRowInputsKt") assertNotNull(bytes, "$name.class is on the test classpath")
            val text = bytes?.toString(Charsets.ISO_8859_1).orEmpty()
            Regex("app/hudcompanion/glasses/[A-Za-z0-9_/$]+").findAll(text).forEach { refs += it.value }
            listOf("java/net/", "okhttp3/", "android/bluetooth/", "Transport", "g2driver").forEach {
                assertFalse(text.contains(it), "$name refers to $it")
            }
        }
        // T1.462: the tiles write the glasses through the port (GlassesControls.port) and read its settings type
        val allowed = listOf("app/hudcompanion/glasses/gate/FrameGuard", "app/hudcompanion/glasses/port/GlassesPort")
        val settings = "app/hudcompanion/glasses/port/GlassesSettings"
        assertTrue(refs.all { ref -> ref == settings || allowed.any { ref == it || ref.startsWith("$it$") } }, "$refs")
        assertTrue(refs.any { it.startsWith("app/hudcompanion/glasses/gate/FrameGuard") }, "the gate reads the table")
    }

    @Test
    fun `readers on other threads never see a level outside 1 to 100 while one writer changes the store`() {
        val inputs = QuickRowInputs(store)
        val stop = AtomicBoolean(false)
        val bad = AtomicReference<QuickRowState?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val readers =
            List(4) {
                thread {
                    runCatching {
                        while (!stop.get()) {
                            val s = inputs.state.value
                            if (s.level !in 1..100) bad.set(s)
                        }
                    }.onFailure { failure.set(it) }
                }
            }
        repeat(1500) {
            inputs.setPaused(it % 2 == 0)
            store.setText("display.brightness", if (it % 7 == 0) "9999" else "${1 + it % 100}")
        }
        stop.set(true)
        readers.forEach { it.join(10_000) }
        assertEquals(null, failure.get())
        assertEquals(null, bad.get())
        assertEquals(store.get(SettingKeys.HUD_PAUSED), inputs.state.value.paused, "settled state equals the store")
        assertEquals(store.get(SettingKeys.BRIGHTNESS), inputs.state.value.level)
    }
}
