// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import app.hudcompanion.glasses.gate.DashWeather
import app.hudcompanion.glasses.gate.DashboardWeather
import app.hudcompanion.hermeslink.link.WeatherAnswer
import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.WeatherCurrentBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The whole chain of one `weather.current` frame to the glasses' frame gate (security review I-7): the phone's codec
 * (`decodeIncoming`), the app's mapping ([LinkWeatherSource.replyOf], [WeatherProcess.forGlasses]) and the gate's own
 * decision ([DashboardWeather.admits], the real `FrameGuard` on the frame the widget run would send). The limits of the
 * protocol (-100..100 Celsius) pass all of it; anything outside them stops at the codec and never reaches the gate.
 */
class WeatherFrameChainTest {
    private val now = 1_794_822_400L // 2026-11-16T09:46:40Z
    private val nowMs = now * 1_000

    @AfterEach
    fun clear() = DashboardWeather.publish(null)

    private fun frame(
        temp: String,
        stamp: String = "2026-11-16T09:45:00Z",
    ): String =
        """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ0","type":"weather.current","ts":"2026-11-16T09:46:00Z",""" +
            """"corr":"01JXYZ0123456789ABCDEFGHJK","body":{"temp_c":$temp,"wmo_code":3,"is_day":true,""" +
            """"fetched_at":"$stamp"}}"""

    /** What the glasses would get for [text], or null where the codec or the mapping stops it. */
    private fun toGlasses(text: String): DashWeather? {
        val decoded = decodeIncoming(text) as? CodecResult.Ok
        val body = decoded?.value?.body as? WeatherCurrentBody
        val reply = body?.let { LinkWeatherSource.replyOf(WeatherAnswer.Current(it), now) } as? WeatherReply.Current
        return reply?.let { WeatherProcess.forGlasses(it, nowMs) }
    }

    @Test
    fun `an answer at the limits of the protocol ends in a frame the gate admits`() {
        val rows = mapOf("-100.0" to -100, "100.0" to 100, "99.5" to 100, "-99.5" to -99, "7.4" to 7, "-0.4" to 0)
        for ((temp, degrees) in rows) {
            val value = toGlasses(frame(temp))
            assertEquals(DashWeather(degrees, 2, nowMs), value, temp)
            assertTrue(DashboardWeather.admits(checkNotNull(value)), "the gate refused $temp")
        }
    }

    @Test
    fun `an answer outside the limits stops at the codec or the mapping, before the gate`() {
        for (temp in listOf("100.1", "-100.1", "1000.0", "1e999", "NaN", "null", "\"7\"")) {
            assertNull(toGlasses(frame(temp)), temp)
        }
        for (stamp in listOf("1969-12-31T23:59:59Z", "2019-12-31T23:59:59Z", "2026-11-17T09:46:41Z", "soon")) {
            assertNull(toGlasses(frame("7.4", stamp)), stamp)
        }
        assertNotNull(toGlasses(frame("7.4")))
    }

    @Test
    fun `the gate refuses a value the app could not have made, and publish keeps it out of the run`() {
        val sent = DashWeather(21, 1, nowMs)
        DashboardWeather.publish(sent)
        for (bad in listOf(DashWeather(101, 1, nowMs), DashWeather(-101, 1, nowMs), DashWeather(21, 17, nowMs))) {
            assertFalse(DashboardWeather.admits(bad), bad.toString())
            DashboardWeather.publish(bad)
            assertEquals(sent, DashboardWeather.latest, "$bad replaced the value")
        }
    }
}
