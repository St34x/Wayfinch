// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.glasses.gate.DashWeather
import app.hudcompanion.glasses.gate.DashboardWeather
import app.hudcompanion.glasses.gate.WidgetChoice
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * The weather push of the widget run with the real driver over a fake GATT behind the adapter's gate and a fake
 * glasses peer ([WidgetPeer]): on connect between the settings and the list, again on each change, alone when the
 * widget key is OFF. The tails are the reference encoder's bytes (research `weather-glasses-frame.md`). JVM only;
 * nothing here was sent to real glasses.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class WeatherPushRunTest {
    private val at = 1_790_000_000_000L

    /** build_weather_push(m, 21.0, unit=1, weather_type=1, update_time=1790000000000) after the magic. */
    private val sunnyTail = "22 1A 1A 18 0A 16 0A 14 0D 00 00 A8 41 10 01 18 01 20 80 D8 C1 A2 8C 34 30 00 40 00"

    /** The same at -3 degrees, WeatherType 5 (rain), Fahrenheit display (unit 2). */
    private val rainTail = "22 1A 1A 18 0A 16 0A 14 0D 00 00 40 C0 10 02 18 05 20 80 D8 C1 A2 8C 34 30 00 40 00"

    private fun lines(prefix: String) = TestHooks.logLines.filter { it.startsWith(prefix) }

    @BeforeEach
    fun clean() {
        TestHooks.reset()
        DashboardWeather.publish(null)
    }

    @AfterEach
    fun restore() {
        DashboardWeather.publish(null)
        DeviceStore.apply("glasses", "fullyBooted", false)
        TestHooks.reset()
    }

    @Test
    fun `with a weather value the connect sends prelude, settings, weather, list, all acked, on the right arm`() {
        DashboardWeather.publish(DashWeather(21, 1, at))
        val peer = WidgetPeer()
        peer.connect()
        peer.run(5_000)
        val right = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x01, 0x0C), right.map { it.service })
        assertTrue(right[2].hex.endsWith(sunnyTail), right[2].hex)
        assertEquals(listOf("widget-experiment: settings=ok list=ok weather=ok"), lines("widget-experiment:"))
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames(left = true))
    }

    @Test
    fun `a new value after the run sends one weather frame in a heartbeat window, the same value nothing`() {
        DashboardWeather.publish(DashWeather(21, 1, at))
        val peer = WidgetPeer()
        peer.connect()
        peer.run(5_000)
        val before = peer.widgetFrames().size
        val beats = peer.heartbeats()
        DashboardWeather.publish(DashWeather(21, 1, at))
        peer.run(2_000)
        assertEquals(before, peer.widgetFrames().size, "an unchanged value sends nothing")
        DashboardWeather.publish(DashWeather(-3, 5, at))
        peer.run(2_000)
        val after = peer.widgetFrames()
        assertEquals(before + 1, after.size)
        assertTrue(after.last().hex.endsWith(rainTail.replace("10 02", "10 01")), after.last().hex)
        assertTrue(peer.heartbeats() > beats, "the weather frame goes inside a heartbeat window")
        assertEquals("widget-experiment: weather=ok", lines("widget-experiment:").last())
    }

    @Test
    fun `with the widget key OFF the setup goes first, then the weather, in Fahrenheit when units are imperial`() {
        DashboardWeather.publish(DashWeather(-3, 5, at))
        val peer = WidgetPeer { WidgetChoice(on = false, twelveHour = false, metric = false) }
        peer.connect()
        peer.run(5_000)
        val right = peer.widgetFrames()
        assertEquals(listOf(0x01, 0x01, 0x01), right.map { it.service }, "prelude, settings, weather in this order")
        assertTrue(right[2].hex.endsWith(rainTail), right[2].hex)
        assertEquals(listOf("widget-experiment: settings=ok weather=ok"), lines("widget-experiment:"))
    }

    @Test
    fun `with the widget key OFF a late value brings the setup first, the next one the weather only`() {
        val peer = WidgetPeer { WidgetChoice(on = false, twelveHour = false, metric = true) }
        peer.connect()
        peer.run(5_000)
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames(), "no value yet: nothing is sent")
        DashboardWeather.publish(DashWeather(21, 1, at))
        peer.run(5_000)
        assertEquals(listOf(0x01, 0x01, 0x01), peer.widgetFrames().map { it.service }, "setup first, then the weather")
        val last = peer.widgetFrames().last().hex
        assertTrue(last.endsWith(sunnyTail), last)
        DashboardWeather.publish(DashWeather(21, 2, at))
        peer.run(3_000)
        assertEquals(4, peer.widgetFrames().size, "the setup was sent on this connection: one weather frame")
        val summaries = lines("widget-experiment:")
        assertEquals(listOf("widget-experiment: off", "widget-experiment: settings=ok weather=ok"), summaries.take(2))
        assertEquals("widget-experiment: weather=ok", summaries.last())
    }

    @Test
    fun `with weather glasses OFF and the key ON the connect has no weather frame and a new value sends nothing`() {
        DashboardWeather.publish(DashWeather(21, 1, at))
        val peer = WidgetPeer { WidgetChoice(on = true, twelveHour = false, metric = true, weather = false) }
        peer.connect()
        peer.run(5_000)
        assertEquals(listOf(0x01, 0x01, 0x0C), peer.widgetFrames().map { it.service }, "prelude, settings, list")
        assertEquals(listOf("widget-experiment: settings=ok list=ok"), lines("widget-experiment:"))
        DashboardWeather.publish(DashWeather(-3, 5, at))
        peer.run(3_000)
        assertEquals(3, peer.widgetFrames().size, "a new value sends nothing")
    }

    @Test
    fun `with weather glasses OFF and the key OFF nothing is sent at all`() {
        DashboardWeather.publish(DashWeather(21, 1, at))
        val peer = WidgetPeer { WidgetChoice(on = false, twelveHour = false, metric = true, weather = false) }
        peer.connect()
        peer.run(5_000)
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        assertEquals(listOf("widget-experiment: off"), lines("widget-experiment:"))
    }

    @Test
    fun `with no weather value and the key OFF nothing is sent, as before`() {
        val peer = WidgetPeer { WidgetChoice(on = false, twelveHour = false, metric = true) }
        peer.connect()
        peer.run(5_000)
        assertEquals(emptyList<ArmFrame>(), peer.widgetFrames())
        assertEquals(listOf("widget-experiment: off"), lines("widget-experiment:"))
    }
}
