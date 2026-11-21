// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import app.hudcompanion.glasses.gate.DashWeather
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The WMO table, both readings, against the references written out here (research `weather-glasses-frame.md`):
 * the vendor icon id = open-g2-hub `hub/weather.py:21-28` with its night rule; the phone glyph = the Faceclaw groups,
 * code 1 as open-g2-hub; and the R45 temperature form in whole degrees.
 */
class WeatherCodesTest {
    /** WMO code -> (glyph kind, vendor WeatherType by day). */
    private val table: Map<Int, Pair<Sky, Int>> =
        mapOf(
            0 to (Sky.SUN to 1),
            1 to (Sky.SUN to 1),
            2 to (Sky.PARTLY to 2),
            3 to (Sky.CLOUD to 2),
            45 to (Sky.FOG to 11),
            48 to (Sky.FOG to 11),
            51 to (Sky.RAIN to 3),
            53 to (Sky.RAIN to 3),
            55 to (Sky.RAIN to 4),
            56 to (Sky.RAIN to 15),
            57 to (Sky.RAIN to 15),
            61 to (Sky.RAIN to 5),
            63 to (Sky.RAIN to 5),
            65 to (Sky.RAIN to 6),
            66 to (Sky.RAIN to 15),
            67 to (Sky.RAIN to 15),
            71 to (Sky.SNOW to 9),
            73 to (Sky.SNOW to 9),
            75 to (Sky.SNOW to 9),
            77 to (Sky.SNOW to 9),
            80 to (Sky.RAIN to 5),
            81 to (Sky.RAIN to 5),
            82 to (Sky.RAIN to 6),
            85 to (Sky.SNOW to 9),
            86 to (Sky.SNOW to 9),
            95 to (Sky.THUNDER to 7),
            96 to (Sky.THUNDER to 7),
            99 to (Sky.THUNDER to 7),
        )

    @Test
    fun `every WMO code of Open-Meteo maps to its glyph and to the reference's icon id by day`() {
        table.forEach { (wmo, want) ->
            assertEquals(want.first, WeatherCodes.sky(wmo), "glyph of $wmo")
            assertEquals(want.second, WeatherCodes.firmwareType(wmo, isDay = true), "icon id of $wmo")
        }
    }

    @Test
    fun `at night only sunny becomes 16 NIGHT, the rest keep their id`() {
        table.forEach { (wmo, want) ->
            val night = if (want.second == 1) 16 else want.second
            assertEquals(night, WeatherCodes.firmwareType(wmo, isDay = false), "icon id of $wmo at night")
        }
    }

    @Test
    fun `a code outside the table draws the cloud and sends icon id 0`() {
        listOf(-1, 4, 44, 50, 100, 1000).forEach {
            assertEquals(Sky.CLOUD, WeatherCodes.sky(it))
            assertEquals(0, WeatherCodes.firmwareType(it, isDay = true))
            assertEquals(0, WeatherCodes.firmwareType(it, isDay = false))
        }
    }

    @Test
    fun `the glasses get whole degrees Celsius, the night-rule icon id and the phone's clock as update time`() {
        val sent = 1_790_000_123_456
        val clear = WeatherReply.Current(21.4, 0, false, null, null, 1_790_000_000)
        assertEquals(DashWeather(21, 16, sent), WeatherProcess.forGlasses(clear, sent))
        val rain = WeatherReply.Current(-2.6, 63, true, -4.0, 0.0, 1_790_000_060)
        assertEquals(DashWeather(-3, 5, sent), WeatherProcess.forGlasses(rain, sent), "not the server's fetched_at")
        val before = System.currentTimeMillis()
        val stamped = WeatherProcess.forGlasses(clear).updateMs
        assertTrue(stamped in before..System.currentTimeMillis(), "the default is the phone's clock now: $stamped")
    }

    @Test
    fun `degrees are whole numbers rounded half up, Celsius or Fahrenheit`() {
        assertEquals(27, WeatherCodes.degrees(27.4, metric = true))
        assertEquals(28, WeatherCodes.degrees(27.5, metric = true))
        assertEquals(-3, WeatherCodes.degrees(-3.4, metric = true))
        assertEquals(-2, WeatherCodes.degrees(-2.5, metric = true))
        assertEquals(0, WeatherCodes.degrees(-0.4, metric = true))
        assertEquals(81, WeatherCodes.degrees(27.0, metric = false))
        assertEquals(32, WeatherCodes.degrees(0.0, metric = false))
        assertEquals(-40, WeatherCodes.degrees(-40.0, metric = false))
        assertEquals(27, WeatherCodes.degrees(-2.8, metric = false))
    }
}
