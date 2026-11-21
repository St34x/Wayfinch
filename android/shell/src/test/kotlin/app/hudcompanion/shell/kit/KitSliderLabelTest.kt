// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * What the Home Brightness tile reads and what TalkBack says (operator 2026-11-16): Auto at rest while auto brightness
 * is on, the percent of the level under a dragging finger at every step, the percent at rest with auto off, and the
 * visible value and the spoken state always name the same thing.
 */
class KitSliderLabelTest {
    private val texts =
        KitSliderTexts(
            name = "Brightness",
            value = { "$it %" },
            state = { "$it percent" },
            auto = "Auto",
            autoOff = "Auto brightness off",
        )

    private fun label(
        level: Int,
        auto: Boolean,
        dragging: Boolean,
    ) = sliderLabel(texts, level, auto, dragging).let { it.first.toString() to it.second.toString() }

    @Test
    fun `auto on at rest reads and speaks Auto whatever the level`() {
        for (level in listOf(1, 30, 60, 99, 100)) {
            assertEquals("Auto" to "Auto", label(level, auto = true, dragging = false), "level $level")
        }
    }

    @Test
    fun `auto off at rest reads and speaks the percent of the level`() {
        for (level in listOf(1, 30, 60, 99, 100)) {
            assertEquals("$level %" to "$level percent", label(level, auto = false, dragging = false), "level $level")
        }
    }

    @Test
    fun `a finger on the tile reads and speaks the percent also while auto is still on`() {
        for (level in KitSliderMath.MIN..KitSliderMath.MAX) {
            val expected = "$level %" to "$level percent"
            assertEquals(expected, label(level, auto = true, dragging = true), "auto on, level $level")
            assertEquals(expected, label(level, auto = false, dragging = true), "auto off, level $level")
        }
    }

    @Test
    fun `a drag shows each step's percent and Auto returns when the finger lifts with auto still on`() {
        val track = SliderTrack(width = 186f, minFill = 48f, slop = 8f, rtl = false)
        val gesture = KitSliderGesture(track, start = 40, downX = 20f, downY = 20f)
        val shown = mutableListOf<String>()
        for (step in 1..6) {
            val move = gesture.move(20f + step * 12f, 20f, timeMs = step * 30L)
            shown += label(move.level, auto = true, dragging = move.phase == SliderPhase.DRAG).first
        }
        val levels = shown.map { it.removeSuffix(" %").toInt() }
        assertEquals(6, shown.size)
        assertFalse(shown.any { it == "Auto" }, "a percent at every step: $shown")
        assertEquals(levels.sorted(), levels, "the percent follows the finger to the right: $shown")
        assertFalse(levels.first() == levels.last(), "the level moved: $shown")
        val atRest = label(levels.last(), auto = true, dragging = false)
        assertEquals("Auto" to "Auto", atRest, "finger lifted, auto still on")
    }

    @Test
    fun `the visible value and the spoken state name the same level in every state`() {
        val states = listOf(true, false).flatMap { auto -> listOf(true, false).map { dragging -> auto to dragging } }
        for (level in KitSliderMath.MIN..KitSliderMath.MAX) {
            for ((auto, dragging) in states) {
                val (value, state) = label(level, auto, dragging)
                val atRestOnAuto = auto && !dragging
                assertEquals(atRestOnAuto, value == "Auto", "value $value at $level auto=$auto dragging=$dragging")
                assertEquals(atRestOnAuto, state == "Auto", "state $state at $level auto=$auto dragging=$dragging")
                if (!atRestOnAuto) assertEquals("$level %", value)
                if (!atRestOnAuto) assertEquals("$level percent", state)
            }
        }
    }
}
