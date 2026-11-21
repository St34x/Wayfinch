// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The tap on the Settings row "Weather location": the first tap shows Android's dialog, a refusal with "ask again"
 * possible shows it again, once Android stops showing it the tap opens the app's system settings, and a granted
 * permission opens the same page (WEATHER-ASK-TAP: the only place where he can take it away). The corner itself shows
 * `--` while refused ([WeatherControllerTest]).
 */
class WeatherAskTest {
    private val page = "android.settings.APPLICATION_DETAILS_SETTINGS"

    @Test
    fun `granted - the app's page in the system settings, asked before or not`() {
        assertEquals(AskStep.OPEN_APP_SETTINGS, WeatherAsk.step(granted = true, asked = false, rationale = false))
        assertEquals(AskStep.OPEN_APP_SETTINGS, WeatherAsk.step(granted = true, asked = true, rationale = false))
        assertEquals(AskStep.OPEN_APP_SETTINGS, WeatherAsk.step(granted = true, asked = true, rationale = true))
        assertEquals(AskStep.OPEN_APP_SETTINGS, WeatherAsk.step(granted = true, asked = false, rationale = true))
    }

    @Test
    fun `never asked - the system dialog`() {
        assertEquals(AskStep.REQUEST, WeatherAsk.step(granted = false, asked = false, rationale = false))
    }

    @Test
    fun `refused once - the dialog again while Android would still show it`() {
        assertEquals(AskStep.REQUEST, WeatherAsk.step(granted = false, asked = true, rationale = true))
    }

    @Test
    fun `refused for good - the app's page in the system settings`() {
        assertEquals(AskStep.OPEN_APP_SETTINGS, WeatherAsk.step(granted = false, asked = true, rationale = false))
    }

    @Test
    fun `only the coarse permission is asked`() {
        assertEquals("android.permission.ACCESS_COARSE_LOCATION", WeatherAsk.PERMISSION)
    }

    @Test
    fun `a tap while granted fires one intent for this build's own package and logs the step`() {
        val port = FakePort(packageName = "org.example.other.build", granted = true)
        val log = mutableListOf<String>()
        WeatherAsk.tapWith(port, log::add)
        assertEquals(listOf(page to "package:org.example.other.build"), port.started)
        assertEquals(listOf("weather: ask step=OPEN_APP_SETTINGS"), log)
        assertTrue(port.requested.isEmpty(), "no system dialog while granted")
        assertFalse(port.asked, "the asked flag is not touched")
    }

    @Test
    fun `a tap while granted opens the page whatever the app asked before`() {
        for (asked in listOf(false, true)) {
            val port = FakePort(granted = true, asked = asked, rationale = !asked)
            WeatherAsk.tapWith(port) {}
            assertEquals(1, port.started.size, "asked=$asked")
            assertEquals(page, port.started.single().first)
        }
    }

    @Test
    fun `a tap while never asked shows the system dialog once and starts no page`() {
        val port = FakePort(granted = false)
        val log = mutableListOf<String>()
        WeatherAsk.tapWith(port, log::add)
        assertEquals(1, port.requested.size)
        assertTrue(port.started.isEmpty())
        assertTrue(port.asked, "the dialog was shown: remembered")
        assertEquals(listOf("weather: ask step=REQUEST"), log)
    }

    @Test
    fun `a tap after a refusal for good opens the page of this package`() {
        val port = FakePort(packageName = "app.example.debug", granted = false, asked = true, rationale = false)
        val log = mutableListOf<String>()
        WeatherAsk.tapWith(port, log::add)
        assertEquals(listOf(page to "package:app.example.debug"), port.started)
        assertTrue(port.requested.isEmpty())
        assertEquals(listOf("weather: ask step=OPEN_APP_SETTINGS"), log)
    }

    private class FakePort(
        override val packageName: String = "app.example",
        private val granted: Boolean,
        override var asked: Boolean = false,
        private val rationale: Boolean = false,
    ) : AskPort {
        val started = mutableListOf<Pair<String, String>>()
        val requested = mutableListOf<Int>()

        override fun granted() = granted

        override fun rationale() = rationale

        override fun request(code: Int) {
            requested += code
        }

        override fun start(
            action: String,
            data: String,
        ) {
            started += action to data
        }
    }
}
