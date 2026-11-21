// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private class StopsMemoryStorage : SettingsStorage {
    private val values = mutableMapOf<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(
        name: String,
        text: String,
    ) {
        values[name] = text
    }
}

/**
 * The number settings of the tree (design settings sub-pages section 2, operator 2026-11-17): the stops are the ones of
 * the design, every stop is a value its key takes and keeps, a stored value that is no stop is one more row in its
 * place, and the three rows are value rows with a sheet, not steppers.
 */
class NumberStopsTest {
    private val settings =
        listOf(
            DisplayPage.BRIGHTNESS_SCALE to listOf(42, 50, 100),
            WeatherUnitsPage.REFRESH to listOf(10, 15, 30, 60, 120, 240),
            BackgroundPage.CONNECT_LIMIT to listOf(0, 20, 40, 60, 120),
        )

    @Test
    fun `the stops are the brightness scales, the weather minutes and the connect limits of the design`() {
        settings.forEach { (setting, stops) -> assertEquals(stops, setting.stops, setting.key.name) }
    }

    @Test
    fun `every stop is a value its key takes and keeps`() {
        settings.forEach { (setting, stops) ->
            val store = SettingsStore(StopsMemoryStorage(), SettingsLog {})
            stops.forEach { stop ->
                store.set(setting.key, stop)
                assertEquals(stop, store.get(setting.key), "${setting.key.name} keeps $stop")
            }
        }
    }

    @Test
    fun `a stored value that is no stop is one more row in its place and a stop adds none`() {
        val stops = listOf(10, 15, 30)
        assertEquals(stops, NumberStops.rows(stops, 15))
        assertEquals(listOf(10, 15, 20, 30), NumberStops.rows(stops, 20))
        assertEquals(listOf(7, 10, 15, 30), NumberStops.rows(stops, 7))
        assertEquals(listOf(10, 15, 30, 31), NumberStops.rows(stops, 31))
    }

    @Test
    fun `the default of each key is a stop, so a fresh install shows a checked row`() {
        val fresh = SettingsStore(StopsMemoryStorage(), SettingsLog {})
        settings.forEach { (setting, stops) ->
            assertTrue(fresh.get(setting.key) in stops, "${setting.key.name} default ${fresh.get(setting.key)}")
        }
    }

    @Test
    fun `the three rows are value rows with a sheet and no page builds a stepper or a slider for them`() {
        val pages = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages")
        listOf("DisplayPage.kt", "WeatherUnitsPage.kt", "BackgroundPage.kt").forEach { name ->
            val text = File(pages, name).readText()
            assertTrue("numberRow(" in text, "$name builds its number row with numberRow")
            assertFalse("StepperRow" in text || "KitSlider" in text || "SeekBar" in text, "$name has a stepper")
        }
        assertFalse(File(pages, "StepperRow.kt").exists())
    }
}
