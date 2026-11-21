// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import app.hudcompanion.hermeslink.link.WeatherAnswer
import app.hudcompanion.protocol.generated.WeatherCurrentBody
import app.hudcompanion.service.ManualTimer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The refresh rules with a fake clock ([ManualTimer]) and a fake server ([Rig.asked]): on the first place, on a move of
 * more than about 1 km, on every connect, every `weather.refresh_minutes`; the permission refused; the log lines.
 */
class WeatherControllerTest {
    private class Rig(
        var minutes: Int = 30,
        var reply: WeatherReply = WeatherReply.Current(-3.4, 61, true, -5.0, 1.0, 1_790_000_000),
    ) {
        val timer = ManualTimer()
        val asked = mutableListOf<CoarsePoint>()
        val logs = mutableListOf<String>()
        val pushed = mutableListOf<WeatherReply.Current?>()
        private val server =
            WeatherSource { point, answer ->
                asked += point
                answer(reply)
            }
        val weather =
            WeatherController(server, timer, { timer.now }, { minutes }).also {
                it.log = { line -> logs += line }
                it.onCurrent = { now -> pushed += now }
            }
    }

    private fun at(
        lat: Double,
        lon: Double,
    ) = checkNotNull(CoarsePoint.of(lat, lon))

    private val home = at(48.856613, 2.352222)
    private val minute = 60_000L

    @Test
    fun `the first place asks at once, a move under 1 km does not, a move over 1 km does`() {
        val rig = Rig()
        rig.weather.located(home)
        assertEquals(1, rig.asked.size)
        rig.weather.located(at(48.858, 2.355)) // rounds to 48.86, 2.36: about 0.7 km
        assertEquals(1, rig.asked.size, "under 1 km: no request")
        rig.weather.located(at(48.87, 2.352222)) // 1.1 km north
        assertEquals(2, rig.asked.size)
    }

    @Test
    fun `the refresh tick asks every 30 minutes by default, and every 5 when the setting says 5`() {
        val rig = Rig()
        rig.weather.located(home)
        rig.timer.advance(30 * minute - 1)
        assertEquals(1, rig.asked.size)
        rig.timer.advance(1)
        assertEquals(2, rig.asked.size)
        rig.timer.advance(30 * minute)
        assertEquals(3, rig.asked.size)
        rig.minutes = 5
        rig.timer.advance(30 * minute) // the tick armed with 30 fires, the next one is 5 minutes
        assertEquals(4, rig.asked.size)
        rig.timer.advance(5 * minute)
        assertEquals(5, rig.asked.size)
    }

    @Test
    fun `every glasses connect asks again for the last place, before a place nothing`() {
        val rig = Rig()
        rig.weather.connected()
        assertEquals(0, rig.asked.size, "no place yet")
        rig.weather.located(home)
        rig.weather.connected()
        rig.weather.connected()
        assertEquals(3, rig.asked.size)
        assertTrue(rig.asked.all { it.lat == 48.86 && it.lon == 2.35 })
    }

    @Test
    fun `an answer is kept, logged without a place and handed to the glasses`() {
        val rig = Rig()
        rig.weather.located(home)
        val now = checkNotNull(rig.weather.state.value.current)
        assertEquals(61, now.wmoCode)
        assertEquals(listOf("weather: update code=61 temp=-3"), rig.logs)
        assertEquals(listOf<WeatherReply.Current?>(now), rig.pushed)
        val digits = listOf("48", "2.35", "856", "352")
        assertFalse(rig.logs.any { line -> digits.any { it in line } }, "no coordinate in the log: ${rig.logs}")
    }

    @Test
    fun `unavailable shows nothing and logs one plain word, never free text`() {
        val rig = Rig(reply = WeatherReply.Unavailable("no-server"))
        rig.weather.located(home)
        assertNull(rig.weather.state.value.current)
        rig.reply = WeatherReply.Unavailable("upstream said 48.86,2.35 is down")
        rig.weather.connected()
        assertEquals(listOf("weather: unavailable reason=no-server", "weather: unavailable reason=other"), rig.logs)
        assertEquals(listOf<WeatherReply.Current?>(null, null), rig.pushed)
    }

    @Test
    fun `offline (the link could not ask) keeps the last value and logs one line`() {
        val rig = Rig()
        rig.weather.located(home)
        val before = rig.weather.state.value
        rig.reply = WeatherReply.Unavailable("offline")
        rig.weather.connected()
        assertEquals(before, rig.weather.state.value)
        assertEquals(1, rig.pushed.size, "the glasses keep their value")
        assertEquals("weather: unavailable reason=offline", rig.logs.last())
    }

    @Test
    fun `the server's answers map to the app's terms, fetched_at to epoch seconds`() {
        val now = 1_794_822_400L // 2026-11-16T09:46:40Z
        val body = WeatherCurrentBody(-3.4, 61, true, null, 1.0, "2026-11-16T09:45:00Z")
        assertEquals(
            WeatherReply.Current(-3.4, 61, true, null, 1.0, 1_794_822_300),
            LinkWeatherSource.replyOf(WeatherAnswer.Current(body), now),
        )
        val broken = WeatherAnswer.Current(body.copy(fetched_at = "yesterday"))
        assertEquals(WeatherReply.Unavailable("invalid"), LinkWeatherSource.replyOf(broken, now))
        val rate = WeatherAnswer.Unavailable("rate")
        assertEquals(WeatherReply.Unavailable("rate"), LinkWeatherSource.replyOf(rate, now))
    }

    @Test
    fun `a fetched_at before 2020 or more than a day ahead of the phone is invalid, the edges are not`() {
        val now = 1_794_822_400L
        val body = WeatherCurrentBody(1.0, 3, true, null, null, "2026-11-16T09:45:00Z")

        fun reply(stamp: String) = LinkWeatherSource.replyOf(WeatherAnswer.Current(body.copy(fetched_at = stamp)), now)
        val tooOld = listOf("0000-01-01T00:00:00Z", "1969-12-31T23:59:59Z", "1970-01-01T00:00:00Z")
        val tooNew = listOf("2026-11-17T09:46:41Z", "2027-11-16T09:45:00Z", "9999-12-31T23:59:59Z")
        for (stamp in tooOld + "2019-12-31T23:59:59Z" + tooNew) {
            assertEquals(WeatherReply.Unavailable("invalid"), reply(stamp), stamp)
        }
        val floor = reply("2020-01-01T00:00:00Z") as WeatherReply.Current
        assertEquals(LinkWeatherSource.MIN_FETCHED_S, floor.fetchedAt)
        val ceiling = reply("2026-11-17T09:46:40Z") as WeatherReply.Current
        assertEquals(now + LinkWeatherSource.MAX_AHEAD_S, ceiling.fetchedAt)
    }

    @Test
    fun `refused permission - no request, no tick, the corner shows nothing, the glasses get nothing new`() {
        val rig = Rig()
        rig.weather.located(home)
        rig.weather.denied()
        assertTrue(rig.weather.state.value.denied)
        assertNull(rig.weather.state.value.current)
        assertEquals(null, rig.pushed.last())
        rig.weather.connected()
        rig.timer.advance(120 * minute)
        assertEquals(1, rig.asked.size, "nothing asked while refused")
        rig.weather.denied()
        assertEquals(2, rig.pushed.size, "a second refusal changes nothing")
        rig.weather.located(home) // granted again, the same place: asked at once
        assertEquals(2, rig.asked.size)
        assertFalse(rig.weather.state.value.denied)
    }
}
