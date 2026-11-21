// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** The battery pill at its edges, with and without charging, with level jumps (the hysteresis memory). */
class BatteryPillEdgeTest {
    /** Expected `low` for (charging, wasLow) = (no, no), (no, yes), (yes, no), (yes, yes); null = no pill. */
    private fun edge(
        percent: Int?,
        vararg expectedLow: Boolean?,
    ) {
        val combos = listOf(false to false, false to true, true to false, true to true)
        combos.forEachIndexed { i, (charging, wasLow) ->
            val got = batteryPill(percent, charging, wasLow)
            val label = "percent=$percent charging=$charging wasLow=$wasLow"
            val want = expectedLow[i]
            if (want == null) {
                assertEquals(BatteryPill.None, got, label)
            } else {
                assertEquals(BatteryPill.Level(requireNotNull(percent), want, charging), got, label)
            }
        }
    }

    @Test
    fun `edge levels with and without charging and the previous low mark`() {
        edge(0, true, true, false, false)
        edge(14, true, true, false, false)
        edge(15, true, true, false, false)
        edge(16, false, true, false, false)
        edge(19, false, true, false, false)
        edge(20, false, false, false, false)
        edge(21, false, false, false, false)
        edge(100, false, false, false, false)
    }

    @Test
    fun `unknown and out of range levels give no pill in every combination`() {
        listOf(null, -1, 101, -100, 1000, Int.MIN_VALUE, Int.MAX_VALUE).forEach {
            edge(it, null, null, null, null)
        }
    }

    @Test
    fun `level jumps keep the low mark only below 20`() {
        val jumps = listOf(100, 15, 100, 10, 18, 10, 19, 20, 5, 19, 100, 15, 50, 16, 14, 100)
        val seen = mutableListOf<Boolean>()
        var low = false
        jumps.forEach {
            low = batteryPill(it, charging = false, wasLow = low).isLow
            seen += low
        }
        val want = listOf(false, true, false, true, true, true, true, false, true, true, false, true, false, false)
        assertEquals(want + listOf(true, false), seen)
    }

    @Test
    fun `an unknown reading in between forgets low, so 17 percent after it is not low`() {
        val seen = mutableListOf<Boolean>()
        var low = false
        listOf(10, null, 17, 10, 101, 17, 10, -1, 12).forEach {
            low = batteryPill(it, charging = false, wasLow = low).isLow
            seen += low
        }
        assertEquals(listOf(true, false, false, true, false, false, true, false, true), seen)
    }

    @Test
    fun `charging mid walk clears low, the level keeps showing and the next unplugged level decides afresh`() {
        var low = false
        val steps =
            listOf(
                Triple(10, false, true),
                Triple(10, true, false),
                Triple(17, true, false),
                Triple(17, false, false),
                Triple(15, false, true),
                Triple(18, false, true),
                Triple(20, false, false),
            )
        steps.forEach { (percent, charging, wantLow) ->
            val pill = batteryPill(percent, charging, low)
            assertEquals(BatteryPill.Level(percent, wantLow, charging), pill, "$percent $charging")
            low = pill.isLow
        }
    }

    @Test
    fun `a long seeded walk equals an independent model of the rules`() {
        val levels = listOf(null, -1, 0, 5, 14, 15, 16, 17, 19, 20, 21, 50, 99, 100, 101)
        val random = Random(381)
        var pill: BatteryPill = BatteryPill.None
        var modelLow = false
        repeat(5000) {
            val percent = levels[random.nextInt(levels.size)]
            val charging = random.nextInt(4) == 0
            val known = percent != null && percent in 0..100
            modelLow =
                when {
                    !known || charging -> false
                    modelLow -> requireNotNull(percent) < 20
                    else -> requireNotNull(percent) <= 15
                }
            pill = batteryPill(percent, charging, pill.isLow)
            val want = if (known) BatteryPill.Level(requireNotNull(percent), modelLow, charging) else BatteryPill.None
            assertEquals(want, pill, "step $it: $percent charging=$charging")
        }
    }

    @Test
    fun `pill and state together, low shows G5L, charging shows G5D, 20 percent clears`() {
        val base =
            GlassesFacts(true, true, true, true, true, GlassesTextState.CONNECTED)
        var pill: BatteryPill = BatteryPill.None
        val walk =
            listOf(
                Triple(40, false, GlassesState.G5_CONNECTED),
                Triple(15, false, GlassesState.G5L_LOW_BATTERY),
                Triple(19, false, GlassesState.G5L_LOW_BATTERY),
                Triple(20, false, GlassesState.G5_CONNECTED),
                Triple(12, false, GlassesState.G5L_LOW_BATTERY),
                Triple(12, true, GlassesState.G5D_CHARGING_IN_CASE),
                Triple(12, false, GlassesState.G5L_LOW_BATTERY),
                Triple(17, true, GlassesState.G5D_CHARGING_IN_CASE),
                Triple(17, false, GlassesState.G5_CONNECTED),
            )
        walk.forEach { (percent, charging, state) ->
            pill = batteryPill(percent, charging, pill.isLow)
            val derived = deriveGlassesState(base.copy(charging = charging, battery = pill))
            assertEquals(state, derived, "$percent $charging")
        }
        val unknown = batteryPill(null, false, true)
        assertEquals(GlassesState.G5_CONNECTED, deriveGlassesState(base.copy(battery = unknown)))
    }
}
