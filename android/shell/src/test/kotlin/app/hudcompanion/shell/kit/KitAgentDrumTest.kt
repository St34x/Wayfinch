// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Design system 5.1 (mockup v2): the agent chip's drum rules, without a screen. */
class KitAgentDrumTest {
    @Test
    fun `one agent has no chip, two or more have one`() {
        assertFalse(KitAgentDrum.shown(0))
        assertFalse(KitAgentDrum.shown(1))
        assertTrue(KitAgentDrum.shown(2))
        assertTrue(KitAgentDrum.shown(7))
    }

    @Test
    fun `with two names a step stops at both ends`() {
        assertEquals(1, KitAgentDrum.step(0, 1, 2))
        assertEquals(0, KitAgentDrum.step(0, -1, 2))
        assertEquals(1, KitAgentDrum.step(1, 1, 2))
        assertEquals(1, KitAgentDrum.step(0, 9, 2))
        assertEquals(0, KitAgentDrum.step(0, 1, 0))
        assertFalse(KitAgentDrum.loops(2))
    }

    @Test
    fun `from three names a step goes round the loop in both directions`() {
        assertTrue(KitAgentDrum.loops(3))
        assertEquals(0, KitAgentDrum.step(4, 1, 5))
        assertEquals(4, KitAgentDrum.step(0, -1, 5))
        assertEquals(2, KitAgentDrum.step(1, 1, 4))
        assertEquals((2 + 12) % 5, KitAgentDrum.step(2, 12, 5))
        assertEquals(((2 - 12) % 5 + 5) % 5, KitAgentDrum.step(2, -12, 5))
        assertEquals(2, KitAgentDrum.step(0, -1, 3))
    }

    @Test
    fun `the strip window holds each name once with the centre in the middle`() {
        assertEquals(listOf(2, 0, 1), KitAgentDrum.window(0, 3))
        assertEquals(listOf(3, 4, 0, 1, 2), KitAgentDrum.window(0, 5))
        assertEquals(listOf(2, 3, 4, 0, 1), KitAgentDrum.window(4, 5))
        assertEquals(listOf(0, 1, 2, 3), KitAgentDrum.window(1, 4)) // the opposite name on the right only
        assertEquals(listOf(5, 6, 7, 0, 1, 2, 3), KitAgentDrum.window(0, 8)) // no further than the faded neighbours
        for (count in 3..12) {
            for (centre in 0 until count) {
                val window = KitAgentDrum.window(centre, count)
                assertEquals(window.size, window.toSet().size, "a name twice at $centre of $count")
                assertTrue(window.indexOf(centre) in 0..window.size / 2, "centre $centre of $count off the middle")
            }
        }
    }

    @Test
    fun `without the loop the window holds only the names that exist on each side`() {
        assertEquals(listOf(0, 1), KitAgentDrum.window(0, 2))
        assertEquals(listOf(0, 1), KitAgentDrum.window(1, 2))
        assertEquals(listOf(0), KitAgentDrum.window(0, 1))
        assertEquals(emptyList<Int>(), KitAgentDrum.window(0, 0))
    }

    @Test
    fun `the highlighted name is opaque and its neighbours fall to 90, 80 and 70 percent`() {
        assertEquals(100, KitAgentDrum.alphaPercent(0))
        assertEquals(listOf(90, 80, 70), (1..3).map(KitAgentDrum::alphaPercent))
        assertEquals(listOf(90, 80, 70), (1..3).map { KitAgentDrum.alphaPercent(-it) })
        assertEquals(0, KitAgentDrum.alphaPercent(4))
        assertEquals(0, KitAgentDrum.alphaPercent(-5))
    }

    @Test
    fun `a swipe to the left brings the next name, to the right the previous, one per step`() {
        assertEquals(1, KitAgentDrum.stepsOf(-48f, 48))
        assertEquals(2, KitAgentDrum.stepsOf(-100f, 48))
        assertEquals(-1, KitAgentDrum.stepsOf(60f, 48))
        assertEquals(0, KitAgentDrum.stepsOf(-47f, 48))
        assertEquals(0, KitAgentDrum.stepsOf(-200f, 0))
    }

    @Test
    fun `TalkBack reads the position from one`() {
        assertEquals(2, KitAgentDrum.position(KitAgentSpec(listOf("assistant", "work", "default"), 1)))
    }
}
