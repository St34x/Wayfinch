// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The v1 rows of T1.364 (SAT-DT-364-01, -02, SAT-R1-R-02, -03, -06) over [TalkRows] and [TalkRouter]. */
class TalkRowsTest {
    private val sources = listOf(null, 1, 2, 3)
    private val talk = setOf(InputAction.TALK_START, InputAction.TALK_START_DISPLAY_ON)

    private fun route(
        state: HudState,
        event: GlassesEvent,
        linkUp: Boolean = true,
    ) = TalkRouter().route(state, event, NOW, linkUp)

    private fun tap(
        kind: GestureKind,
        source: Int?,
    ) = GlassesEvent.Gesture(kind, source)

    @Test
    fun `SAT-DT-364-01 no gesture but the hold starts talk, in any state, from any source`() {
        for (state in HudState.entries) {
            for (kind in GestureKind.entries) {
                for (source in sources) {
                    val action = route(state, tap(kind, source))
                    assertFalse(action in talk, "$state $kind $source -> $action")
                }
            }
        }
        val talkRows = TalkRows.rows.filterValues { it in talk }.keys
        assertEquals(setOf(Input.LONG_PRESS), talkRows.map { it.second }.toSet())
    }

    @Test
    fun `D-9 on DB-00 tap and swipes do nothing, a double tap only wakes, a hold talks with the display on`() {
        for (source in sources) {
            assertEquals(InputAction.IGNORED, route(HudState.DB_00_DARK, tap(GestureKind.TAP, source)))
            assertEquals(InputAction.IGNORED, route(HudState.DB_00_DARK, tap(GestureKind.SWIPE_UP, source)))
            assertEquals(InputAction.IGNORED, route(HudState.DB_00_DARK, tap(GestureKind.SWIPE_DOWN, source)))
            assertEquals(InputAction.WAKE, route(HudState.DB_00_DARK, tap(GestureKind.DOUBLE_TAP, source)))
        }
        for (arm in Arm.entries) {
            val hold = GlassesEvent.LongPress(arm)
            assertEquals(InputAction.TALK_START_DISPLAY_ON, route(HudState.DB_00_DARK, hold))
            assertEquals(InputAction.NO_CONNECTION_DISPLAY_ON, route(HudState.DB_00_DARK, hold, linkUp = false))
        }
    }

    @Test
    fun `a hold on DB-01 and DB-09 starts talk with the link up and is DB-02x with the link down`() {
        for (state in listOf(HudState.DB_01_HOME, HudState.DB_09_ANSWER)) {
            for (arm in Arm.entries) {
                assertEquals(InputAction.TALK_START, route(state, GlassesEvent.LongPress(arm)))
                assertEquals(InputAction.NO_CONNECTION, route(state, GlassesEvent.LongPress(arm), linkUp = false))
            }
        }
    }

    @Test
    fun `inside a session a tap sends now while listening, a double tap ends it, a hold starts nothing`() {
        val session =
            listOf(
                HudState.DB_02_LISTENING,
                HudState.DB_02S_SENDING,
                HudState.DB_02W_WAITING,
                HudState.DB_09F_FOLLOW_UP,
            )
        for (source in sources) {
            assertEquals(InputAction.TALK_SEND_NOW, route(HudState.DB_02_LISTENING, tap(GestureKind.TAP, source)))
            for (state in session) {
                assertEquals(InputAction.TALK_END, route(state, tap(GestureKind.DOUBLE_TAP, source)), "$state")
            }
        }
        for (state in session) {
            Arm.entries.forEach { assertEquals(InputAction.IGNORED, route(state, GlassesEvent.LongPress(it))) }
        }
        assertEquals(InputAction.DISPLAY_OFF, route(HudState.DB_01_HOME, tap(GestureKind.DOUBLE_TAP, 1)))
        assertEquals(InputAction.CLEAR, route(HudState.DB_09_ANSWER, tap(GestureKind.DOUBLE_TAP, 3)))
    }

    @Test
    fun `SAT-R1-R-03 the ring has exactly the power of a temple, in every state for every input`() {
        for (state in HudState.entries) {
            for (kind in GestureKind.entries) {
                assertEquals(route(state, tap(kind, 1)), route(state, tap(kind, 2)), "$state $kind")
                assertEquals(route(state, tap(kind, 1)), route(state, tap(kind, 3)), "$state $kind")
            }
            val temple = route(state, GlassesEvent.LongPress(Arm.TEMPLE_1))
            assertEquals(temple, route(state, GlassesEvent.LongPress(Arm.RING)), "$state hold")
            assertEquals(temple, route(state, GlassesEvent.LongPress(Arm.TEMPLE_3)), "$state hold")
        }
    }

    @Test
    fun `SAT-R1-R-02 a gesture from a source other than 1, 2, 3 or none matches no row`() {
        for (source in listOf(0, 4, 255, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            for (state in HudState.entries) {
                for (kind in GestureKind.entries) {
                    assertEquals(InputAction.IGNORED, route(state, tap(kind, source)), "$state $kind $source")
                }
            }
        }
    }

    @Test
    fun `SAT-R1-R-06 no row and no action answers, approves, denies or dismisses a card`() {
        val card = listOf("CARD", "ANSWER", "APPROVE", "DENY", "DISMISS", "REPLY")
        val names = InputAction.entries.map { it.name }
        assertTrue(names.none { name -> card.any { it in name } }, "$names")
        assertEquals(10, InputAction.entries.size, "a new action must be argued here: $names")
    }

    @Test
    fun `the other events of the port match no row`() {
        listOf(GlassesEvent.LinkUp, GlassesEvent.LinkDown, GlassesEvent.PageLost).forEach {
            assertEquals(InputAction.IGNORED, route(HudState.DB_01_HOME, it))
        }
    }

    private companion object {
        const val NOW = 50_000L
    }
}
