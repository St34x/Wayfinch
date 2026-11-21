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
    fun `a step moves one name and stops at both ends, the drum does not wrap`() {
        assertEquals(2, KitAgentDrum.step(1, 1, 4))
        assertEquals(0, KitAgentDrum.step(1, -1, 4))
        assertEquals(0, KitAgentDrum.step(0, -1, 4))
        assertEquals(3, KitAgentDrum.step(3, 1, 4))
        assertEquals(3, KitAgentDrum.step(0, 9, 4))
        assertEquals(0, KitAgentDrum.step(0, 1, 0))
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
