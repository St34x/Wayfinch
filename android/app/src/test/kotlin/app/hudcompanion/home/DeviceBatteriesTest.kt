// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.home

import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.moduleapi.BrokerIds
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The per-device battery map (T1.357b, ring-ready prep (a)): the `g2` entry is the `battery.glasses` glance and the
 * T1.345 notification value; a value for another id is kept and changes nothing on Home; an unknown level is the
 * slot's empty form; nothing is published twice for the same reading.
 */
class DeviceBatteriesTest {
    private val glances = RecordingGlances()
    private val reports = mutableListOf<Pair<Int?, Int?>>()
    private val batteries = DeviceBatteries(glances) { g2, r1 -> reports += g2 to r1 }

    private fun battery(
        level: Int?,
        charging: Boolean = false,
        device: String = "g2",
    ) = batteries.onBattery(GlassesEvent.Battery(level, charging, device))

    @Test
    fun `a g2 level is published as the glasses glance and reported to the notification`() {
        battery(85)
        assertEquals(listOf(BrokerIds.BATTERY_GLASSES to GlanceValue(GlyphId.BATTERY_4, "85%")), glances.published)
        assertEquals(listOf<Pair<Int?, Int?>>(85 to null), reports)
        assertEquals(85, batteries.g2)
    }

    @Test
    fun `the same reading again publishes and reports nothing`() {
        battery(40)
        battery(40)
        assertEquals(1, glances.published.size)
        assertEquals(1, reports.size)
        battery(40, charging = true)
        assertEquals(GlanceValue(GlyphId.CHARGING, "40%"), glances.published.last().second)
        assertEquals(2, reports.size)
    }

    @Test
    fun `an unknown or out of range level publishes the empty slot and reports unknown`() {
        battery(50)
        for (level in listOf(null, -1, 101)) {
            battery(level)
            assertNull(glances.published.last().second, "$level")
            assertNull(batteries.g2, "$level")
            assertEquals(null to null, reports.last(), "$level")
        }
        assertEquals(2, glances.published.size)
    }

    @Test
    fun `a value for another device is kept and changes nothing on Home`() {
        battery(70)
        battery(33, device = "r1")
        battery(12, device = "x9")
        assertEquals(1, glances.published.size)
        assertEquals(70, batteries.g2)
        assertEquals(DeviceBatteries.Level(33, false), batteries.level("r1"))
        assertEquals(DeviceBatteries.Level(12, false), batteries.level("x9"))
        assertEquals(70 to 33, reports.last())
    }

    @Test
    fun `the level glyph steps every 20 percent and the text is the number with a percent sign`() {
        val expected =
            mapOf(
                0 to GlyphId.BATTERY_0,
                19 to GlyphId.BATTERY_0,
                20 to GlyphId.BATTERY_1,
                59 to GlyphId.BATTERY_2,
                60 to GlyphId.BATTERY_3,
                80 to GlyphId.BATTERY_4,
                100 to GlyphId.BATTERY_4,
            )
        for ((percent, glyph) in expected) {
            val value = DeviceBatteries.glanceOf(DeviceBatteries.Level(percent, charging = false))
            assertEquals(GlanceValue(glyph, "$percent%"), value, "$percent")
            assertEquals(true, value?.textAllowed(), "$percent")
        }
    }

    /** The glance port of the test: every publish, in order. */
    private class RecordingGlances : GlancePort {
        val published = mutableListOf<Pair<String, GlanceValue?>>()

        override fun publish(
            kind: String,
            value: GlanceValue?,
        ) {
            published += kind to value
        }
    }
}
