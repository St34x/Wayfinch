// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Color.Phone
import app.hudcompanion.uitokens.generated.Color.PhoneDark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Boundary rules of the inline Brightness slider (T1.413 round 6, spec 7.2, UX-APP-125), written from the spec numbers
 * and not from the implementation: range 1..100, fw = 48 + (cw - 48) x (level - 1) / 99, a drag starts only when
 * |dx| > |dy| past the slop, a tap never changes the level, at most one send per 300 ms plus the final value.
 */
class KitSliderBoundaryRulesTest {
    // cw 186 (412 wide), min fill 48, so the fill grows 138 over 99 levels; slop 8
    private val track = SliderTrack(width = 186f, minFill = 48f, slop = 8f, rtl = false)
    private val rtl = track.copy(rtl = true)
    private val span = 138f

    @Test
    fun `the fill width at the clamp edges 0 1 100 and 101 is the spec formula`() {
        assertEquals(48f, KitSliderMath.fillWidth(186f, 48f, 0))
        assertEquals(48f, KitSliderMath.fillWidth(186f, 48f, 1))
        assertEquals(186f, KitSliderMath.fillWidth(186f, 48f, 100))
        assertEquals(186f, KitSliderMath.fillWidth(186f, 48f, 101))
        assertEquals(48f, KitSliderMath.fillWidth(186f, 48f, Int.MIN_VALUE))
        assertEquals(186f, KitSliderMath.fillWidth(186f, 48f, Int.MAX_VALUE))
        // 360 wide: cw 160, level 50 = 49 of 99 steps of 112
        assertEquals(48f + 112f * 49f / 99f, KitSliderMath.fillWidth(160f, 48f, 50), 1e-3f)
    }

    @Test
    fun `clamp holds 1 to 100 on both sides`() {
        assertEquals(1, KitSliderMath.clamp(Int.MIN_VALUE))
        assertEquals(1, KitSliderMath.clamp(-1))
        assertEquals(1, KitSliderMath.clamp(0))
        assertEquals(1, KitSliderMath.clamp(1))
        assertEquals(2, KitSliderMath.clamp(2))
        assertEquals(99, KitSliderMath.clamp(99))
        assertEquals(100, KitSliderMath.clamp(100))
        assertEquals(100, KitSliderMath.clamp(101))
        assertEquals(100, KitSliderMath.clamp(Int.MAX_VALUE))
    }

    @Test
    fun `a gesture started outside the range reads the clamped level`() {
        assertEquals(1, KitSliderGesture(track, 0, 10f, 10f).level)
        assertEquals(100, KitSliderGesture(track, 101, 10f, 10f).level)
        assertEquals(1, KitSliderMath.level(0, 0f, track))
        assertEquals(100, KitSliderMath.level(101, 0f, track))
    }

    @Test
    fun `dragging the whole span from either end reaches the other end and no further`() {
        assertEquals(100, KitSliderMath.level(1, span, track))
        assertEquals(100, KitSliderMath.level(1, span + 0.4f, track))
        assertEquals(100, KitSliderMath.level(1, span * 3, track))
        assertEquals(1, KitSliderMath.level(100, -span, track))
        assertEquals(1, KitSliderMath.level(100, -span - 50f, track))
        // one level short of the end
        assertEquals(99, KitSliderMath.level(1, span - span / 99f, track))
        assertEquals(2, KitSliderMath.level(100, -span + span / 99f, track))
        // dragging against the end does nothing
        assertEquals(1, KitSliderMath.level(1, -10f, track))
        assertEquals(100, KitSliderMath.level(100, 10f, track))
    }

    @Test
    fun `in RTL the ends swap and the span is the same`() {
        assertEquals(100, KitSliderMath.level(1, -span, rtl))
        assertEquals(1, KitSliderMath.level(100, span, rtl))
        assertEquals(1, KitSliderMath.level(1, span, rtl))
        assertEquals(100, KitSliderMath.level(100, -span, rtl))
        assertEquals(100, KitSliderMath.level(50, -5_000f, rtl))
        assertEquals(1, KitSliderMath.level(50, 5_000f, rtl))
        val g = KitSliderGesture(rtl, 30, 150f, 40f)
        // 10 px to the left is past the slop: 10 x 99 / 138 = 7.2 levels up, rounded to 7
        assertEquals(37, g.move(140f, 40f, 0L).level)
        assertEquals(23, KitSliderGesture(rtl, 30, 150f, 40f).move(160f, 40f, 0L).level)
    }

    @Test
    fun `a track not wider than its minimum fill never changes the level`() {
        val flat = SliderTrack(width = 48f, minFill = 48f, slop = 8f, rtl = false)
        assertEquals(30, KitSliderMath.level(30, 500f, flat))
        assertEquals(30, KitSliderMath.level(30, -500f, flat))
    }

    @Test
    fun `slop boundary equal dx and dy scrolls and one pixel more horizontal drags`() {
        fun phaseAt(
            x: Float,
            y: Float,
        ): SliderPhase = KitSliderGesture(track, 30, 100f, 100f).move(x, y, 0L).phase
        assertEquals(SliderPhase.SCROLL, phaseAt(110f, 110f))
        assertEquals(SliderPhase.SCROLL, phaseAt(90f, 110f))
        assertEquals(SliderPhase.SCROLL, phaseAt(110f, 90f))
        assertEquals(SliderPhase.SCROLL, phaseAt(90f, 90f))
        assertEquals(SliderPhase.DRAG, phaseAt(111f, 110f))
        assertEquals(SliderPhase.DRAG, phaseAt(89f, 110f))
        assertEquals(SliderPhase.DRAG, phaseAt(111f, 90f))
        assertEquals(SliderPhase.SCROLL, phaseAt(110f, 111f))
        assertEquals(SliderPhase.SCROLL, phaseAt(100f, 120f))
        assertEquals(SliderPhase.DRAG, phaseAt(120f, 100f))
    }

    @Test
    fun `a move of exactly the slop is still undecided and a move past it decides`() {
        assertEquals(SliderPhase.PENDING, KitSliderGesture(track, 30, 100f, 100f).move(108f, 100f, 0L).phase)
        assertEquals(SliderPhase.PENDING, KitSliderGesture(track, 30, 100f, 100f).move(100f, 92f, 0L).phase)
        assertEquals(SliderPhase.DRAG, KitSliderGesture(track, 30, 100f, 100f).move(108.5f, 100f, 0L).phase)
        assertEquals(SliderPhase.SCROLL, KitSliderGesture(track, 30, 100f, 100f).move(100f, 108.5f, 0L).phase)
    }

    @Test
    fun `the first decision stays for the rest of the gesture`() {
        val drag = KitSliderGesture(track, 30, 100f, 100f)
        drag.move(115f, 100f, 0L)
        val back = drag.move(115f, 160f, 20L)
        assertEquals(SliderPhase.DRAG, back.phase)
        val scroll = KitSliderGesture(track, 30, 100f, 100f)
        scroll.move(100f, 120f, 0L)
        val sideways = scroll.move(180f, 120f, 20L)
        assertEquals(SliderPhase.SCROLL, sideways.phase)
        assertEquals(30, sideways.level)
        assertEquals(false, sideways.send)
        assertEquals(SliderEnd.None, scroll.up())
    }

    @Test
    fun `a drag back to the touch-down point returns the start level`() {
        val g = KitSliderGesture(track, 30, 100f, 100f)
        g.move(100f + span / 2, 100f, 0L)
        val home = g.move(100f, 100f, 50L)
        assertEquals(30, home.level)
        assertEquals(SliderEnd.Drag(30), g.up())
    }

    @Test
    fun `a touch that never leaves the slop ends as a tap at any level`() {
        for (level in listOf(1, 2, 50, 99, 100)) {
            val g = KitSliderGesture(track, level, 0f, 0f)
            g.move(5f, 5f, 10L)
            g.move(0f, 0f, 20L)
            assertEquals(level, g.level, "level $level")
            assertEquals(SliderEnd.Tap, g.up(), "level $level")
        }
    }

    @Test
    fun `a drag cancelled mid-way still ends with the level it reached`() {
        val g = KitSliderGesture(track, 30, 100f, 100f)
        g.move(100f + span / 99f * 12, 100f, 0L)
        assertEquals(SliderEnd.Drag(42), g.up())
    }

    @Test
    fun `the throttle opens at exactly 300 ms and not at 299`() {
        val g = KitSliderGesture(track, 1, 0f, 40f)
        assertEquals(true, g.move(x(0), 40f, 1_000L).send)
        assertEquals(false, g.move(x(1), 40f, 1_299L).send)
        assertEquals(true, g.move(x(2), 40f, 1_300L).send)
        assertEquals(false, g.move(x(3), 40f, 1_599L).send)
        assertEquals(true, g.move(x(4), 40f, 1_600L).send)
    }

    @Test
    fun `the throttle window is measured from the last send and not from the last move`() {
        val g = KitSliderGesture(track, 1, 0f, 40f)
        assertEquals(true, g.move(x(0), 40f, 0L).send)
        for (i in 1..9) assertEquals(false, g.move(x(i), 40f, i * 30L).send, "move $i")
        assertEquals(true, g.move(x(10), 40f, 300L).send)
    }

    @Test
    fun `ten moves in 270 ms send at most twice and every move changes the level`() {
        val g = KitSliderGesture(track, 20, 0f, 40f)
        val steps = (1..10).map { g.move(x(it), 40f, it * 27L) }
        assertEquals(true, steps.count { it.send } in 1..2)
        assertEquals(10, steps.count { it.changed })
        assertEquals(37, steps.last().level)
        assertEquals(SliderEnd.Drag(37), g.up())
    }

    @Test
    fun `a move that leaves the level unchanged does not send`() {
        val g = KitSliderGesture(track, 1, 0f, 40f)
        assertEquals(true, g.move(x(3), 40f, 0L).send)
        val still = g.move(x(3), 40f, 900L)
        assertEquals(false, still.changed)
        assertEquals(false, still.send)
    }

    @Test
    fun `a new gesture sends its first move at once whatever the last one did`() {
        KitSliderGesture(track, 1, 0f, 40f).move(x(5), 40f, 10_000L)
        assertEquals(true, KitSliderGesture(track, 6, 0f, 40f).move(x(5), 40f, 10_010L).send)
    }

    /** A pointer x, from a touch-down at x 0, that is past the slop and exactly [levels] above the first drag level. */
    private fun x(levels: Int): Float = 10f + levels * span / 99f

    @Test
    fun `the haptic ticks sit on the 10 percent crossings and the two ends only`() {
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(2, 1))
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(99, 100))
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(50, 100))
        assertEquals(SliderTick.EDGE, KitSliderMath.tick(50, 1))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(1, 1))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(100, 100))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(1, 2))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(91, 99))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(9, 10))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(29, 30))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(30, 31))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(31, 39))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(39, 40))
        assertEquals(SliderTick.TEN, KitSliderMath.tick(90, 89))
        assertEquals(SliderTick.NONE, KitSliderMath.tick(99, 90))
    }

    @Test
    fun `TalkBack steps are 5 percent and stop at both ends`() {
        assertEquals(6, KitSliderMath.step(1, 1))
        assertEquals(100, KitSliderMath.step(100, 1))
        assertEquals(100, KitSliderMath.step(96, 1))
        assertEquals(1, KitSliderMath.step(1, -1))
        assertEquals(1, KitSliderMath.step(5, -1))
        assertEquals(95, KitSliderMath.step(100, -1))
        assertEquals(50, KitSliderMath.step(50, 0))
    }

    @Test
    fun `the disabled alpha is 38 percent`() {
        assertEquals(0.38f, disabledAlpha(), 1e-6f)
    }

    @Test
    fun `a small tile is a card unless it is a switch that is on, in both themes`() {
        val on = quickTileLook(KitQuickTileKind.SWITCH, on = true, night = false)
        assertEquals(Phone.ACCENT.toInt(), on.fill)
        assertEquals(Phone.ON_ACCENT.toInt(), on.content)
        assertEquals(0, on.edge)
        val onDark = quickTileLook(KitQuickTileKind.SWITCH, on = true, night = true)
        assertEquals(PhoneDark.ACCENT.toInt(), onDark.fill)
        assertEquals(PhoneDark.ON_ACCENT.toInt(), onDark.content)
        assertEquals(0, onDark.edge)
        for (kind in KitQuickTileKind.entries) {
            val off = quickTileLook(kind, on = false, night = true)
            assertEquals(PhoneDark.SURFACE.toInt(), off.fill, "$kind off")
            assertEquals(PhoneDark.ON_SURFACE.toInt(), off.content, "$kind off")
            assertEquals(PhoneDark.OUTLINE_VARIANT.toInt(), off.edge, "$kind off")
        }
        val button = quickTileLook(KitQuickTileKind.BUTTON, on = true, night = false)
        assertEquals(Phone.SURFACE.toInt(), button.fill)
        assertEquals(Phone.OUTLINE_VARIANT.toInt(), button.edge)
    }
}
