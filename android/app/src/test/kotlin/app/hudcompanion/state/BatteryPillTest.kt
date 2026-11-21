// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.381b: the glasses battery pill rules (UX-DEV-22..25, E70, E71, E125). */
class BatteryPillTest {
    private fun pill(
        percent: Int?,
        charging: Boolean = false,
        wasLow: Boolean = false,
    ) = batteryPill(percent, charging, wasLow)

    @Test
    fun `no pill while the level is unknown or out of range`() {
        listOf(null, -1, 101, 255, Int.MIN_VALUE, Int.MAX_VALUE).forEach {
            assertEquals(BatteryPill.None, pill(it), "$it")
            assertEquals(BatteryPill.None, pill(it, charging = true, wasLow = true), "$it charging")
        }
        assertFalse(BatteryPill.None.isLow)
    }

    @Test
    fun `a known level shows, 0 and 100 included`() {
        assertEquals(BatteryPill.Level(87, low = false, charging = false), pill(87))
        assertEquals(BatteryPill.Level(100, low = false, charging = false), pill(100))
        assertEquals(BatteryPill.Level(0, low = true, charging = false), pill(0))
    }

    @Test
    fun `low at 15 and below, not at 16`() {
        assertTrue(pill(15).isLow)
        assertTrue(pill(12).isLow)
        assertFalse(pill(16).isLow)
        assertFalse(pill(40).isLow)
    }

    @Test
    fun `once low it stays low up to 19 and clears at 20`() {
        listOf(16, 17, 19).forEach { assertTrue(pill(it, wasLow = true).isLow, "$it") }
        listOf(20, 21, 60).forEach { assertFalse(pill(it, wasLow = true).isLow, "$it") }
    }

    @Test
    fun `16 to 19 are not low when the pill was not low`() {
        listOf(16, 17, 19).forEach { assertFalse(pill(it, wasLow = false).isLow, "$it") }
    }

    @Test
    fun `charging clears low at once but keeps the level and the charging mark`() {
        assertEquals(BatteryPill.Level(12, low = false, charging = true), pill(12, charging = true, wasLow = true))
        assertEquals(BatteryPill.Level(3, low = false, charging = true), pill(3, charging = true))
        assertEquals(BatteryPill.Level(17, low = false, charging = true), pill(17, charging = true, wasLow = true))
    }

    @Test
    fun `charging that stops at 17 percent is not low again until the level falls to 15`() {
        val charging = pill(17, charging = true, wasLow = true)
        val stopped = pill(17, charging = false, wasLow = charging.isLow)
        assertFalse(stopped.isLow)
        assertTrue(pill(15, wasLow = stopped.isLow).isLow)
    }

    @Test
    fun `a series of readings walks through the hysteresis`() {
        var low = false
        val seen =
            listOf(40, 16, 15, 16, 19, 20, 19, 14, 20, 21).map {
                low = pill(it, wasLow = low).isLow
                low
            }
        assertEquals(listOf(false, false, true, true, true, false, false, true, false, false), seen)
    }

    @Test
    fun `an unknown reading forgets the low mark, the next known level decides afresh`() {
        val none = pill(null, wasLow = true)
        assertEquals(BatteryPill.None, none)
        assertFalse(pill(17, wasLow = none.isLow).isLow)
    }

    @Test
    fun `the thresholds are 15 and 20`() {
        assertEquals(15, LOW_BATTERY_AT)
        assertEquals(20, LOW_BATTERY_CLEARS_AT)
    }
}
