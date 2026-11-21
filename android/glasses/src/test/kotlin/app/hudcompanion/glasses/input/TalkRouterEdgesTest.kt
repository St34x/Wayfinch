// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Edges of the talk rows and the tap-then-hold window: the whole state x input grid against a table written from the
 * UX rows (not from the code), the window measured from the last single tap, and events that must not move it.
 */
class TalkRouterEdgesTest {
    private val hold = GlassesEvent.LongPress(Arm.RING)
    private val homeStates = listOf(HudState.DB_01_HOME, HudState.DB_09_ANSWER, HudState.DB_00_DARK)

    private fun tap(source: Int? = 1) = GlassesEvent.Gesture(GestureKind.TAP, source)

    private fun talkFor(state: HudState) =
        if (state == HudState.DB_00_DARK) InputAction.TALK_START_DISPLAY_ON else InputAction.TALK_START

    /** The spec rows (UX 8.1, 8.4) that are not ignored; link up. */
    private val specRows =
        listOf(
            Triple(HudState.DB_01_HOME, Input.DOUBLE_TAP, InputAction.DISPLAY_OFF),
            Triple(HudState.DB_01_HOME, Input.LONG_PRESS, InputAction.TALK_START),
            Triple(HudState.DB_00_DARK, Input.DOUBLE_TAP, InputAction.WAKE),
            Triple(HudState.DB_00_DARK, Input.LONG_PRESS, InputAction.TALK_START_DISPLAY_ON),
            Triple(HudState.DB_09_ANSWER, Input.DOUBLE_TAP, InputAction.CLEAR),
            Triple(HudState.DB_09_ANSWER, Input.LONG_PRESS, InputAction.TALK_START),
            Triple(HudState.DB_02_LISTENING, Input.TAP, InputAction.TALK_SEND_NOW),
            Triple(HudState.DB_02_LISTENING, Input.DOUBLE_TAP, InputAction.TALK_END),
            Triple(HudState.DB_02S_SENDING, Input.DOUBLE_TAP, InputAction.TALK_END),
            Triple(HudState.DB_02W_WAITING, Input.DOUBLE_TAP, InputAction.TALK_END),
            Triple(HudState.DB_09F_FOLLOW_UP, Input.DOUBLE_TAP, InputAction.TALK_END),
        )

    private fun spec(
        state: HudState,
        input: Input,
        linkUp: Boolean,
    ): InputAction {
        val row = specRows.firstOrNull { it.first == state && it.second == input }?.third ?: InputAction.IGNORED
        return when {
            linkUp -> row
            row == InputAction.TALK_START -> InputAction.NO_CONNECTION
            row == InputAction.TALK_START_DISPLAY_ON -> InputAction.NO_CONNECTION_DISPLAY_ON
            else -> row
        }
    }

    private fun event(
        input: Input,
        source: Int?,
    ): GlassesEvent =
        when (input) {
            Input.TAP -> GlassesEvent.Gesture(GestureKind.TAP, source)
            Input.DOUBLE_TAP -> GlassesEvent.Gesture(GestureKind.DOUBLE_TAP, source)
            Input.SWIPE_UP -> GlassesEvent.Gesture(GestureKind.SWIPE_UP, source)
            Input.SWIPE_DOWN -> GlassesEvent.Gesture(GestureKind.SWIPE_DOWN, source)
            Input.LONG_PRESS -> GlassesEvent.LongPress(Arm.entries.firstOrNull { it.source == source } ?: Arm.RING)
        }

    @Test
    fun `every state and input from every source and link state gives the spec row, nothing else`() {
        val cases =
            HudState.entries.flatMap { state ->
                Input.entries.flatMap { input ->
                    listOf(null, 1, 2, 3).flatMap { source ->
                        listOf(true, false).map { linkUp -> listOf(state, input, source, linkUp) }
                    }
                }
            }
        assertEquals(7 * 5 * 4 * 2, cases.size)
        for (case in cases) {
            val state = case[0] as HudState
            val input = case[1] as Input
            val source = case[2] as Int?
            val linkUp = case[3] as Boolean
            val got = TalkRouter().route(state, event(input, source), NOW, linkUp)
            assertEquals(spec(state, input, linkUp), got, "$state $input src=$source link=$linkUp")
        }
    }

    @Test
    fun `a hold inside the window is ignored even with the link down, no connection band and no wake`() {
        for (state in homeStates) {
            val router = TalkRouter()
            router.route(state, tap(), NOW, true)
            assertEquals(InputAction.IGNORED, router.route(state, hold, NOW + 500, false), "$state")
            val afterWindow =
                if (state == HudState.DB_00_DARK) InputAction.NO_CONNECTION_DISPLAY_ON else InputAction.NO_CONNECTION
            assertEquals(afterWindow, router.route(state, hold, NOW + 1001, false), "$state")
        }
    }

    @Test
    fun `the window runs from the last tap, a hold does not close it, the edge is 1000 ms inside`() {
        val state = HudState.DB_01_HOME
        val router = TalkRouter()
        router.route(state, tap(), NOW, true)
        assertEquals(InputAction.IGNORED, router.route(state, hold, NOW, true), "same millisecond")
        assertEquals(InputAction.IGNORED, router.route(state, hold, NOW + 1, true))
        assertEquals(InputAction.IGNORED, router.route(state, hold, NOW + 900, true), "a second hold, same window")
        router.route(state, tap(2), NOW + 900, true)
        assertEquals(InputAction.IGNORED, router.route(state, hold, NOW + 1900, true), "the later tap moves the window")
        assertEquals(InputAction.TALK_START, router.route(state, hold, NOW + 1901, true))
        assertEquals(InputAction.TALK_START, router.route(state, hold, NOW + 1902, true), "a talk start closes nothing")
    }

    @Test
    fun `a tap that acts as its own row or is ignored by it opens the window all the same`() {
        val router = TalkRouter()
        assertEquals(InputAction.TALK_SEND_NOW, router.route(HudState.DB_02_LISTENING, tap(), NOW, true))
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_01_HOME, hold, NOW + 500, true))
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_00_DARK, tap(3), NOW + 600, true))
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_00_DARK, hold, NOW + 1500, true))
        assertEquals(InputAction.TALK_START_DISPLAY_ON, router.route(HudState.DB_00_DARK, hold, NOW + 1601, true))
    }

    @Test
    fun `a time before the last tap counts as inside the window`() {
        val router = TalkRouter()
        router.route(HudState.DB_01_HOME, tap(), NOW, true)
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_01_HOME, hold, NOW - 1, true))
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_01_HOME, hold, 0, true))
    }

    @Test
    fun `a gesture from an unknown source neither opens the window nor moves a real one`() {
        val state = HudState.DB_01_HOME
        for (source in listOf(0, 4, 255, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val fresh = TalkRouter()
            fresh.route(state, tap(source), NOW, true)
            assertEquals(InputAction.TALK_START, fresh.route(state, hold, NOW + 100, true), "src=$source")
            val real = TalkRouter()
            real.route(state, tap(1), NOW, true)
            real.route(state, tap(source), NOW + 900, true)
            assertEquals(InputAction.TALK_START, real.route(state, hold, NOW + 1001, true), "src=$source")
        }
    }

    @Test
    fun `other events of the port do not open, move or close the window`() {
        val state = HudState.DB_01_HOME
        val battery = GlassesEvent.Battery(50, true, "g2")
        val others = listOf(GlassesEvent.LinkUp, GlassesEvent.LinkDown, GlassesEvent.PageLost, battery)
        val router = TalkRouter()
        others.forEach { assertEquals(InputAction.IGNORED, router.route(state, it, NOW, true)) }
        assertEquals(InputAction.TALK_START, router.route(state, hold, NOW + 10, true), "no tap, no window")
        router.route(state, tap(), NOW + 100, true)
        others.forEach { router.route(state, it, NOW + 900, true) }
        assertEquals(InputAction.IGNORED, router.route(state, hold, NOW + 1100, true), "still inside")
        assertEquals(InputAction.TALK_START, router.route(state, hold, NOW + 1101, true), "not moved by the events")
    }

    @Test
    fun `a double tap or a swipe opens no window, a hold after them talks`() {
        for (state in homeStates) {
            for (kind in listOf(GestureKind.DOUBLE_TAP, GestureKind.SWIPE_UP, GestureKind.SWIPE_DOWN)) {
                val router = TalkRouter()
                router.route(state, GlassesEvent.Gesture(kind, 1), NOW, true)
                assertEquals(talkFor(state), router.route(state, hold, NOW + 100, true), "$state $kind")
            }
        }
    }

    @Test
    fun `routers keep no shared state, a tap on one opens no window on another`() {
        TalkRouter().route(HudState.DB_01_HOME, tap(), NOW, true)
        assertEquals(InputAction.TALK_START, TalkRouter().route(HudState.DB_01_HOME, hold, NOW + 1, true))
        for (state in homeStates) {
            assertEquals(talkFor(state), TalkRouter().route(state, hold, NOW, true))
        }
    }

    private companion object {
        const val NOW = 200_000L
    }
}
