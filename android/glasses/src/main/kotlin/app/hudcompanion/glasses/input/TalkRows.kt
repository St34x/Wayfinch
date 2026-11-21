// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

/** The v1 states the glasses input rows name (ids of the dashboard v1 UX spec, 8.1 and 8.4). */
public enum class HudState {
    DB_00_DARK,
    DB_01_HOME,
    DB_09_ANSWER,
    DB_02_LISTENING,
    DB_02S_SENDING,
    DB_02W_WAITING,
    DB_09F_FOLLOW_UP,
}

/** One input as the rows see it: the driver's four gestures and the hold (`GlassesEvent.LongPress`). */
public enum class Input { TAP, DOUBLE_TAP, SWIPE_UP, SWIPE_DOWN, LONG_PRESS }

/**
 * What a row asks the Home owner to do (T1.357 / T1.367 wire it). `IGNORED`: no visible change, no mic, nothing sent.
 * The `*_DISPLAY_ON` actions turn the dark display on first (D-9); `NO_CONNECTION*` is `DB-02x` (the mic stays off).
 * There is no card action (answer, approve, deny, dismiss): the glasses never act on a card in v1 (SAT-R1-R-06).
 */
public enum class InputAction {
    IGNORED,
    DISPLAY_OFF,
    WAKE,
    CLEAR,
    TALK_START,
    TALK_START_DISPLAY_ON,
    NO_CONNECTION,
    NO_CONNECTION_DISPLAY_ON,
    TALK_SEND_NOW,
    TALK_END,
}

/**
 * The v1 router rows as data: one table for every source (both temples, the ring, the sourceless text gestures), so a
 * ring input never has a row of its own (SAT-R1-R-03). A pair that is not listed is `IGNORED`; later features add rows
 * and change none. A tap is never a talk start; on `DB-00` only a double tap wakes and a hold starts talk (D-9).
 */
public object TalkRows {
    public val rows: Map<Pair<HudState, Input>, InputAction> =
        mapOf(
            (HudState.DB_01_HOME to Input.DOUBLE_TAP) to InputAction.DISPLAY_OFF,
            (HudState.DB_01_HOME to Input.LONG_PRESS) to InputAction.TALK_START,
            (HudState.DB_00_DARK to Input.DOUBLE_TAP) to InputAction.WAKE,
            (HudState.DB_00_DARK to Input.LONG_PRESS) to InputAction.TALK_START_DISPLAY_ON,
            (HudState.DB_09_ANSWER to Input.DOUBLE_TAP) to InputAction.CLEAR,
            (HudState.DB_09_ANSWER to Input.LONG_PRESS) to InputAction.TALK_START,
            (HudState.DB_02_LISTENING to Input.TAP) to InputAction.TALK_SEND_NOW,
            (HudState.DB_02_LISTENING to Input.DOUBLE_TAP) to InputAction.TALK_END,
            (HudState.DB_02S_SENDING to Input.DOUBLE_TAP) to InputAction.TALK_END,
            (HudState.DB_02W_WAITING to Input.DOUBLE_TAP) to InputAction.TALK_END,
            (HudState.DB_09F_FOLLOW_UP to Input.DOUBLE_TAP) to InputAction.TALK_END,
        )

    public fun action(
        state: HudState,
        input: Input,
    ): InputAction = rows[state to input] ?: InputAction.IGNORED
}
