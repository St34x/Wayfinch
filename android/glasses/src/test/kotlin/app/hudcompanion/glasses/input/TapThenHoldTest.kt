// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.EventMapping
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * D-13 (UX-D-60) and SAT-R1-R-07 with a fake clock: a hold within 1000 ms after a single tap from any source starts
 * nothing; one last-tap time for all sources. The recorded S42 run-2 and run-4 sequences are fixtures.
 */
class TapThenHoldTest {
    private val talkStates = listOf(HudState.DB_01_HOME, HudState.DB_09_ANSWER, HudState.DB_00_DARK)
    private val tapSources = listOf(1, 2, 3, null)

    private fun talk(state: HudState) =
        if (state == HudState.DB_00_DARK) InputAction.TALK_START_DISPLAY_ON else InputAction.TALK_START

    private fun holdAfterTap(
        state: HudState,
        tapSource: Int?,
        arm: Arm,
        delayMs: Long,
    ): InputAction {
        val router = TalkRouter()
        router.route(state, GlassesEvent.Gesture(GestureKind.TAP, tapSource), T0, true)
        return router.route(state, GlassesEvent.LongPress(arm), T0 + delayMs, true)
    }

    @Test
    fun `SAT-R1-R-07 tap then hold at 720 or 999 ms is nothing, at 1001 ms talk, every arm and tap source`() {
        for (state in talkStates) {
            for (source in tapSources) {
                for (arm in Arm.entries) {
                    val case = "$state tap=$source hold=$arm"
                    assertEquals(InputAction.IGNORED, holdAfterTap(state, source, arm, 720), case)
                    assertEquals(InputAction.IGNORED, holdAfterTap(state, source, arm, 999), case)
                    assertEquals(InputAction.IGNORED, holdAfterTap(state, source, arm, 1000), case)
                    assertEquals(talk(state), holdAfterTap(state, source, arm, 1001), case)
                }
            }
        }
    }

    @Test
    fun `a hold with no tap before it talks, a double tap or a swipe opens no window`() {
        for (state in talkStates) {
            for (arm in Arm.entries) {
                assertEquals(talk(state), TalkRouter().route(state, GlassesEvent.LongPress(arm), T0, true))
                for (kind in listOf(GestureKind.DOUBLE_TAP, GestureKind.SWIPE_UP, GestureKind.SWIPE_DOWN)) {
                    val router = TalkRouter()
                    router.route(state, GlassesEvent.Gesture(kind, 2), T0, true)
                    assertEquals(talk(state), router.route(state, GlassesEvent.LongPress(arm), T0 + 720, true))
                }
            }
        }
    }

    @Test
    fun `the last tap counts, a tap from a source that is no input opens no window`() {
        val router = TalkRouter()
        router.route(HudState.DB_01_HOME, GlassesEvent.Gesture(GestureKind.TAP, 1), T0, true)
        router.route(HudState.DB_01_HOME, GlassesEvent.Gesture(GestureKind.TAP, 2), T0 + 900, true)
        val hold = GlassesEvent.LongPress(Arm.TEMPLE_3)
        assertEquals(InputAction.IGNORED, router.route(HudState.DB_01_HOME, hold, T0 + 1500, true))
        val fresh = TalkRouter()
        fresh.route(HudState.DB_01_HOME, GlassesEvent.Gesture(GestureKind.TAP, 4), T0, true)
        assertEquals(InputAction.TALK_START, fresh.route(HudState.DB_01_HOME, hold, T0 + 720, true))
    }

    @Test
    fun `fixture S42 run 2 - tap on source 3, event 9 from source 3 0_72 s later - starts nothing`() {
        assertEquals(listOf(InputAction.IGNORED, InputAction.IGNORED), replay(HudState.DB_01_HOME, RUN_2))
        assertEquals(listOf(InputAction.TALK_START), replay(HudState.DB_01_HOME, RUN_2.drop(1)), "control: no tap")
    }

    @Test
    fun `fixture S42 run 4 - three ring holds and their releases, four sourceless swipes - three talk starts`() {
        val actions = replay(HudState.DB_01_HOME, RUN_4)
        assertEquals(List(3) { InputAction.TALK_START }, actions.filter { it != InputAction.IGNORED })
        assertEquals(7, actions.size, "three holds and four swipes; the releases are no events")
        val dark = replay(HudState.DB_00_DARK, RUN_4).filter { it != InputAction.IGNORED }
        assertEquals(List(3) { InputAction.TALK_START_DISPLAY_ON }, dark)
    }

    /** Decodes a recorded sequence as the port does, then routes it at the recorded times. */
    private fun replay(
        state: HudState,
        log: List<Recorded>,
    ): List<InputAction> {
        val router = TalkRouter()
        return log.mapNotNull { rec ->
            val event =
                when (rec.gesture) {
                    null -> EventMapping.sysEvent(checkNotNull(rec.type), rec.source)
                    else -> EventMapping.gesture(rec.gesture, rec.source)
                }
            event?.let { router.route(state, it, rec.atMs, true) }
        }
    }

    /** One recorded driver event: a gesture name (touch) or a sys event type, its source and its time. */
    private data class Recorded(
        val atMs: Long,
        val source: Int?,
        val gesture: String? = null,
        val type: Int? = null,
    )

    private companion object {
        const val T0 = 100_000L

        fun ms(
            minute: Int,
            second: Int,
            milli: Int,
        ): Long = (minute * 60L + second) * 1000L + milli

        /** `s42-result-2026-11-02.md` run 2: `single_tap` source 3 at 13:54:20.637, event 9 source 3 at 21.356. */
        val RUN_2 =
            listOf(
                Recorded(ms(54, 20, 637), 3, gesture = "single_tap"),
                Recorded(ms(54, 21, 356), 3, type = 9),
            )

        /** Run 4 (14:31-14:32): event 9 / 10 with source 2 and the four sourceless `swipe_up` text events. */
        val RUN_4 =
            listOf(
                Recorded(ms(31, 45, 679), 2, type = 9),
                Recorded(ms(31, 46, 442), 2, type = 10),
                Recorded(ms(31, 56, 715), 2, type = 9),
                Recorded(ms(31, 57, 556), 2, type = 10),
                Recorded(ms(32, 1, 622), null, gesture = "swipe_up"),
                Recorded(ms(32, 2, 715), null, gesture = "swipe_up"),
                Recorded(ms(32, 3, 14), null, gesture = "swipe_up"),
                Recorded(ms(32, 5, 82), null, gesture = "swipe_up"),
                Recorded(ms(32, 7, 276), 2, type = 9),
                Recorded(ms(32, 10, 320), 2, type = 10),
            )
    }
}
