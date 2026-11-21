// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.core.settings.WidgetEmptyMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the widget experiment reads from the app settings (spec widget-v1 section 7). */
class WidgetChoiceTest {
    private class MapStorage : SettingsStorage {
        val values = mutableMapOf<String, String>()

        override fun read(name: String): String? = values[name]

        override fun write(
            name: String,
            text: String,
        ) {
            values[name] = text
        }
    }

    private val storage = MapStorage()
    private val store = SettingsStore(storage, SettingsLog {})

    @Test
    fun `with nothing stored the experiment is on, Celsius, and the clock follows the phone`() {
        val on24 = WidgetChoice.of(store) { true }
        assertTrue(on24.on)
        assertTrue(on24.metric)
        assertFalse(on24.twelveHour)
        assertTrue(WidgetChoice.of(store) { false }.twelveHour, "a 12-hour phone")
        assertTrue(storage.values.isEmpty(), "reading stores nothing")
    }

    @Test
    fun `the key off, a forced clock and Fahrenheit are read as stored`() {
        storage.values["glasses.widget_experiment"] = "false"
        storage.values["display.clock_24h"] = "false"
        storage.values["units.metric"] = "false"
        val choice = WidgetChoice.of(store) { true }
        assertFalse(choice.on)
        assertTrue(choice.twelveHour, "clock_24h false = 12 h whatever the phone says")
        assertFalse(choice.metric)
        storage.values["display.clock_24h"] = "true"
        assertFalse(WidgetChoice.of(store) { false }.twelveHour, "clock_24h true = 24 h")
    }

    @Test
    fun `a damaged value reads as the default, on`() {
        storage.values["glasses.widget_experiment"] = "maybe"
        assertTrue(WidgetChoice.of(store) { true }.on)
        assertEquals(true, WidgetChoice.DEFAULT.on)
    }

    @Test
    fun `the empty mode is hide unless widget empty_mode says no_tasks`() {
        assertEquals(WidgetEmptyMode.HIDE, WidgetChoice.of(store) { true }.emptyMode)
        assertEquals(WidgetEmptyMode.HIDE, WidgetChoice.DEFAULT.emptyMode)
        storage.values["widget.empty_mode"] = "no_tasks"
        assertEquals(WidgetEmptyMode.NO_TASKS, WidgetChoice.of(store) { true }.emptyMode)
        storage.values["widget.empty_mode"] = "show"
        assertEquals(WidgetEmptyMode.HIDE, WidgetChoice.of(store) { true }.emptyMode)
    }

    @Test
    fun `the weather to the glasses is on with nothing stored and off as stored (weather glasses)`() {
        assertTrue(WidgetChoice.of(store) { true }.weather)
        assertTrue(WidgetChoice.DEFAULT.weather)
        storage.values["weather.glasses"] = "false"
        assertFalse(WidgetChoice.of(store) { true }.weather)
        storage.values["weather.glasses"] = "maybe"
        assertTrue(WidgetChoice.of(store) { true }.weather, "a damaged value reads as the default, on")
    }
}
