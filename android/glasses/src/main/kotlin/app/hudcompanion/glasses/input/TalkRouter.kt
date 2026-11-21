// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent

/**
 * Turns a glasses input event into the [TalkRows] action for a state. Rules on top of the rows:
 * - a gesture whose source is not a temple (1, 3), the ring (2) or none (the sourceless text gestures) matches no row;
 * - D-13 (UX-D-60): a hold within [MENU_WINDOW_MS] after a single tap from any source is the firmware's menu gesture
 *   and does nothing; one last-tap time for all sources, opened by single taps only; the tap still acts as its row.
 * - a talk start with the server link not up is `NO_CONNECTION` (`DB-02x`, the mic stays off).
 * [nowMs] is a monotonic clock; a time before the last tap counts as inside the window. One caller thread.
 */
public class TalkRouter {
    private var lastTapMs: Long? = null

    public fun route(
        state: HudState,
        event: GlassesEvent,
        nowMs: Long,
        linkUp: Boolean,
    ): InputAction =
        when (event) {
            is GlassesEvent.Gesture -> gesture(state, event, nowMs)
            is GlassesEvent.LongPress -> if (inMenuWindow(nowMs)) InputAction.IGNORED else hold(state, linkUp)
            else -> InputAction.IGNORED
        }

    private fun gesture(
        state: HudState,
        event: GlassesEvent.Gesture,
        nowMs: Long,
    ): InputAction {
        if (event.source !in SOURCES) return InputAction.IGNORED
        if (event.kind == GestureKind.TAP) lastTapMs = nowMs
        val input =
            when (event.kind) {
                GestureKind.TAP -> Input.TAP
                GestureKind.DOUBLE_TAP -> Input.DOUBLE_TAP
                GestureKind.SWIPE_UP -> Input.SWIPE_UP
                GestureKind.SWIPE_DOWN -> Input.SWIPE_DOWN
            }
        return TalkRows.action(state, input)
    }

    private fun inMenuWindow(nowMs: Long): Boolean = lastTapMs?.let { nowMs - it <= MENU_WINDOW_MS } ?: false

    private fun hold(
        state: HudState,
        linkUp: Boolean,
    ): InputAction =
        when (val action = TalkRows.action(state, Input.LONG_PRESS)) {
            InputAction.TALK_START -> if (linkUp) action else InputAction.NO_CONNECTION
            InputAction.TALK_START_DISPLAY_ON -> if (linkUp) action else InputAction.NO_CONNECTION_DISPLAY_ON
            else -> action
        }

    public companion object {
        public const val MENU_WINDOW_MS: Long = 1000

        /** The driver source numbers a gesture may carry: the temples, the ring, and none. */
        private val SOURCES = setOf(null, 1, 2, 3)
    }
}
