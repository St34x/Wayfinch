// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The weather push byte for byte against the reference encoder (research `weather-glasses-frame.md`): the oracle hex
 * below is what even-g2-protocol `widgets/dashboard.py:build_weather_push` (the same bytes as open-g2-hub
 * `lib/protocol/dashboard.dart:buildWeatherPush`) printed for the same inputs with no strings, run offline on this
 * host; never our builder. The frame gate passes exactly these frames and nothing near them.
 */
class WeatherFrameTest {
    private fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    private fun bytes(text: String): ByteArray = text.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    /** build_weather_push(0x2A, 21.0, unit=1, weather_type=1, update_time=1790000000000). */
    private val sunny21 =
        "08 02 10 2A 22 1A 1A 18 0A 16 0A 14 0D 00 00 A8 41 10 01 18 01 20 80 D8 C1 A2 8C 34 30 00 40 00"

    /** build_weather_push(0x9D, -3.0, unit=2, weather_type=16, update_time=1790000000000). */
    private val night3 =
        "08 02 10 9D 01 22 1A 1A 18 0A 16 0A 14 0D 00 00 40 C0 10 02 18 10 20 80 D8 C1 A2 8C 34 30 00 40 00"

    /** build_weather_push(0x2A, 0.0, unit=1, weather_type=0, update_time=0). */
    private val zero = "08 02 10 2A 22 15 1A 13 0A 11 0A 0F 0D 00 00 00 00 10 01 18 00 20 00 30 00 40 00"

    private val guard = FrameGuard()

    @Test
    fun `the weather frame equals the reference encoder's bytes for three inputs`() {
        assertEquals(sunny21, hex(WidgetFrames.weather(0x2A, DashWeather(21, 1, 1_790_000_000_000), 1)))
        assertEquals(night3, hex(WidgetFrames.weather(0x9D, DashWeather(-3, 16, 1_790_000_000_000), 2)))
        assertEquals(zero, hex(WidgetFrames.weather(0x2A, DashWeather(0, 0, 0), 1)))
    }

    @Test
    fun `the reference frames pass the gate on 0x01 command 2 for every magic, unit and icon id`() {
        assertTrue(guard.decide(0x01, bytes(sunny21)).allowed)
        assertTrue(guard.decide(0x01, bytes(night3)).allowed)
        assertTrue(guard.decide(0x01, bytes(zero)).allowed)
        for (magic in 0L..255L) {
            for (unit in 1..2) {
                for (type in 0..16) {
                    val frame = WidgetFrames.weather(magic, DashWeather(-40 + type * 5, type, 1_790_000_000_000), unit)
                    assertTrue(guard.decide(0x01, frame).allowed, "magic $magic unit $unit type $type")
                }
            }
        }
    }

    @Test
    fun `every change of a fixed byte of the weather frame (tags, lengths, the zero fields) is denied`() {
        val frame = bytes(sunny21)
        val values = setOf(3, 13, 14, 15, 16, 18, 20) + (22..27) // magic, float, unit, type, update time
        for (at in frame.indices.filter { it !in values }) {
            for (delta in listOf(1, 0x40, 0x80)) {
                val changed = frame.copyOf().also { it[at] = (it[at] + delta).toByte() }
                assertFalse(guard.decide(0x01, changed).allowed, "byte $at +$delta passed: ${hex(changed)}")
            }
        }
        assertFalse(guard.decide(0x01, frame.copyOf(frame.size - 1)).allowed, "cut by one byte")
        assertFalse(guard.decide(0x01, frame + byteArrayOf(0x48, 0x00)).allowed, "one more top-level field")
    }

    @Test
    fun `a temperature outside -100 to 100 or an update time past 2100 is denied, the limits themselves pass`() {
        fun frame(
            celsius: Int,
            updateMs: Long,
        ) = WidgetFrames.weather(0x2A, DashWeather(celsius, 1, updateMs), 1)
        val sent = 1_790_000_000_000
        for (celsius in listOf(-100, -1, 0, 100)) {
            assertTrue(guard.decide(0x01, frame(celsius, sent)).allowed, "$celsius C")
        }
        for (updateMs in listOf(0L, sent, WidgetFrames.MAX_UPDATE_MS)) {
            assertTrue(guard.decide(0x01, frame(21, updateMs)).allowed, "update time $updateMs")
        }
        for (celsius in listOf(101, -101, 1_000_000_000, -1_000_000_000, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertFalse(guard.decide(0x01, frame(celsius, sent)).allowed, "$celsius C")
        }
        for (updateMs in listOf(WidgetFrames.MAX_UPDATE_MS + 1, 5_000_000_000_000L, Long.MAX_VALUE)) {
            assertFalse(guard.decide(0x01, frame(21, updateMs)).allowed, "update time $updateMs")
        }
        assertEquals(100, WidgetFrames.MAX_CELSIUS, "the protocol's own bound of temp_c")
    }

    @Test
    fun `unit 3, icon id 17, half a degree, a status string, a package id and another service are denied`() {
        val unit3 = bytes(sunny21.replace("10 01 18 01", "10 03 18 01"))
        val type17 = bytes(sunny21.replace("10 01 18 01", "10 01 18 11"))
        val half = bytes(sunny21.replace("0D 00 00 A8 41", "0D 00 00 AC 41")) // 21.5
        val withText =
            bytes(
                "08 02 10 2A 22 21 1A 1F 0A 1D 0A 1B 0D 00 00 A8 41 10 01 18 01 20 80 D8 C1 A2 8C 34 " +
                    "2A 05 53 75 6E 6E 79 30 00 40 00",
            )
        val withPackage = bytes("08 02 10 2A 22 1C 08 01" + sunny21.substringAfter("22 1A"))
        listOf(unit3, type17, half, withText, withPackage).forEach {
            assertFalse(guard.decide(0x01, it).allowed, hex(it))
        }
        assertFalse(guard.decide(0x0C, bytes(sunny21)).allowed, "the weather frame on the quick list service")
        assertFalse(guard.decide(0x03, bytes(sunny21)).allowed, "the weather frame on the menu service")
    }
}
