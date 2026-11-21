// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.413 round 6 (UX-APP-125): the inline Brightness slider's level, fill, slop, tap, burst and tick rules. */
class KitSliderLogicTest {
    // 412 wide: cw 186, min fill 48 (density 1, so dp = px); slop 8
    private val track = SliderTrack(width = 186f, minFill = 48f, slop = 8f, rtl = false)
    private val span = track.width - track.minFill

    private fun dxFor(levels: Int): Float = levels * span / (KitSliderMath.MAX - KitSliderMath.MIN)

    @Test
    fun `fw is 48 plus (cw - 48) x (level - 1) over 99 at 412 and 360`() {
        assertEquals(48f, KitSliderMath.fillWidth(186f, 48f, 1))
        assertEquals(186f, KitSliderMath.fillWidth(186f, 48f, 100))
        assertEquals(48f + 138f * 49f / 99f, KitSliderMath.fillWidth(186f, 48f, 50), 1e-4f)
        assertEquals(160f, KitSliderMath.fillWidth(160f, 48f, 100))
        assertEquals(48f + 112f * 29f / 99f, KitSliderMath.fillWidth(160f, 48f, 30), 1e-4f)
        // the level is clamped first, so the fill never leaves the tile
        assertEquals(48f, KitSliderMath.fillWidth(186f, 48f, 0))
        assertEquals(186f, KitSliderMath.fillWidth(186f, 48f, 250))
    }

    @Test
    fun `level of x follows the fill edge 1 to 1 and clamps to 1 to 100`() {
        for (target in KitSliderMath.MIN..KitSliderMath.MAX) {
            val edge = KitSliderMath.fillWidth(track.width, track.minFill, target) - track.minFill
            assertEquals(target, KitSliderMath.level(1, edge, track), "fill edge of $target")
        }
        assertEquals(30, KitSliderMath.level(30, 0f, track))
        assertEquals(40, KitSliderMath.level(30, dxFor(10), track))
        assertEquals(20, KitSliderMath.level(30, -dxFor(10), track))
        assertEquals(100, KitSliderMath.level(50, 1_000f, track))
        assertEquals(1, KitSliderMath.level(50, -1_000f, track))
        assertEquals(1, KitSliderMath.clamp(0))
        assertEquals(100, KitSliderMath.clamp(101))
    }

    @Test
    fun `in RTL a leftward drag raises the level`() {
        val rtl = track.copy(rtl = true)
        assertEquals(40, KitSliderMath.level(30, -dxFor(10), rtl))
        assertEquals(20, KitSliderMath.level(30, dxFor(10), rtl))
    }

    @Test
    fun `a horizontal drag moves relative to the touch-down point, not to the touch point`() {
        // touch down far to the end of a level-30 fill: no jump, the level moves by the drag only
        val g = KitSliderGesture(track, 30, 170f, 40f)
        assertEquals(30, g.level)
        val step = g.move(170f + dxFor(10), 41f, 16L)
        assertEquals(SliderPhase.DRAG, step.phase)
        assertEquals(40, step.level)
        assertEquals(SliderEnd.Drag(40), g.up())
    }

    @Test
    fun `a mostly vertical drag is a scroll and changes nothing`() {
        val g = KitSliderGesture(track, 30, 100f, 40f)
        val steps = listOf(g.move(103f, 52f, 10L), g.move(110f, 80f, 20L), g.move(160f, 200f, 30L))
        steps.forEach {
            assertEquals(SliderPhase.SCROLL, it.phase)
            assertEquals(30, it.level)
            assertEquals(false, it.changed)
            assertEquals(false, it.send)
        }
        assertEquals(30, g.level)
        assertEquals(SliderEnd.None, g.up())
    }

    @Test
    fun `past the slop only abs dx greater than abs dy starts a drag`() {
        assertEquals(SliderPhase.SCROLL, KitSliderGesture(track, 30, 100f, 40f).move(110f, 50f, 0L).phase)
        assertEquals(SliderPhase.DRAG, KitSliderGesture(track, 30, 100f, 40f).move(110f, 49f, 0L).phase)
        // inside the slop: still undecided, level unchanged
        val inside = KitSliderGesture(track, 30, 100f, 40f).move(105f, 41f, 0L)
        assertEquals(SliderPhase.PENDING, inside.phase)
        assertEquals(30, inside.level)
    }

    @Test
    fun `a tap changes nothing and ends as a tap (PS-23)`() {
        for (x in listOf(2f, 60f, 120f, 184f)) {
            val g = KitSliderGesture(track, 30, x, 40f)
            val wobble = g.move(x + 3f, 42f, 40L)
            assertEquals(30, wobble.level, "tap at $x")
            assertEquals(false, wobble.send)
            assertEquals(30, g.level, "tap at $x")
            assertEquals(SliderEnd.Tap, g.up())
        }
    }

    @Test
    fun `10 drag moves within 300 ms give at most 2 sends plus the final value`() {
        val g = KitSliderGesture(track, 1, 50f, 40f)
        val steps = (1..10).map { i -> g.move(50f + i * dxFor(6), 40f, i * 29L) }
        val sends = steps.filter { it.send }.map { it.level }
        assertTrue(sends.size <= 2, "sends during the burst: $sends")
        assertTrue(sends.isNotEmpty(), "the first move sends at once")
        assertEquals(61, steps.last().level)
        assertEquals(SliderEnd.Drag(61), g.up())
        assertEquals(10, steps.count { it.changed }, "the mirror gain follows every move")
    }

    @Test
    fun `a long drag sends at most once per 300 ms`() {
        val g = KitSliderGesture(track, 1, 0f, 40f)
        val steps = (1..60).map { i -> g.move(i * dxFor(1), 40f, i * 16L) }
        val sendTimes = steps.withIndex().filter { it.value.send }.map { (it.index + 1) * 16L }
        sendTimes.zipWithNext().forEach { (a, b) -> assertTrue(b - a >= 300L, "sends at $a and $b") }
        assertTrue(sendTimes.size <= 1 + 60 * 16 / 300)
    }

    @Test
    fun `haptic ticks fire at every 10 percent crossing and at 1 and 100, none per 1 percent`() {
        assertEquals(SliderTick.TEN, KitSliderMath.tick(19, 20))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(20, 19))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(38, 52))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(25, 26))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(40, 40))
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(2, 1))
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(95, 100))
    }

    @Test
    fun `a TalkBack step is plus or minus 5 percent, clamped`() {
        assertEquals(35, KitSliderMath.step(30, 1))
        assertEquals(25, KitSliderMath.step(30, -1))
        assertEquals(100, KitSliderMath.step(98, 1))
        assertEquals(1, KitSliderMath.step(3, -1))
        assertEquals(5, KitSliderMath.A11Y_STEP)
    }
}
