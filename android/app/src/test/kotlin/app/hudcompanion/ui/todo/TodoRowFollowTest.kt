// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * QA-264b: the PD-07 row follows the finger 1:1. The model is the Android touch rule the row lives under: a move
 * reaches the row at `finger - translation` in its own coordinates (the parent applies the child's inverse matrix),
 * and the row sets its translation from that with [followOffset] on every move. Device proof:
 * `TodoRowTouchInstrumentedTest` (QA branch).
 */
class TodoRowFollowTest {
    private val width = 1000

    /** The row's translation after the finger moved from [start] to [end] in [moves] even steps (row starts at 0). */
    private fun dragged(
        start: Float,
        end: Float,
        moves: Int = 20,
    ): Float {
        var translation = 0f
        val down = start // the down event: the row is not translated yet
        for (step in 1..moves) {
            val finger = start + (end - start) * step / moves
            translation = followOffset(translation, finger - translation, down)
        }
        return translation
    }

    @Test
    fun `the row moves as far as the finger, either way`() {
        assertEquals(700f, dragged(100f, 800f), 0.01f)
        assertEquals(-650f, dragged(900f, 250f), 0.01f)
    }

    @Test
    fun `a finger that rests keeps the row still`() {
        var translation = dragged(0f, 300f)
        repeat(5) { translation = followOffset(translation, 300f - translation, 0f) }
        assertEquals(300f, translation, 0.01f)
    }

    @Test
    fun `a swipe of 0_6 of the row deletes it and one of 0_4 does not`() {
        assertTrue(swipeDeletes(dragged(0f, 0.6f * width), width))
        assertFalse(swipeDeletes(dragged(0f, 0.4f * width), width))
    }

    @Test
    fun `a long press drag of one row height moves one place`() {
        assertEquals(1, dragSteps(dragged(10f, 130f), 120))
        assertEquals(-2, dragSteps(dragged(300f, 60f), 120))
    }
}
