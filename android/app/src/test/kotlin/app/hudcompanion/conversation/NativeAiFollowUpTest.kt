// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.settings.FollowUpRearm
import app.hudcompanion.glasses.gate.NativeAiDecoder
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * After an answer (operator decision 2026-11-16): the window goes back to listening with ONE ENTER (fresh magic), by
 * `voice.follow_up_rearm` - after the glasses' STREAM_COMPLETE plus `voice.follow_up_rearm_delay_ms`, 4 s after the
 * answer's end frame when STREAM_COMPLETE never comes, on his first words, or never; his follow-up words then go out
 * live as ASK. After `voice.follow_up_silence_s` with no words the mic stops and the window keeps the answer: no EXIT.
 * Frames byte-exact, magics included (every frame takes the next magic from 1). STREAM_COMPLETE goes through the real
 * decoder of `:glasses`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiFollowUpTest {
    private val heard = "который час"
    private val more = "и ещё"
    private val chunk = NativeAiFrames.replyChunks("answer").single()

    /** EVENT (cmd 8) with STREAM_COMPLETE (type 2): `08 08 10 01 52 02 08 02`. */
    private val streamComplete = byteArrayOf(0x08, 0x08, 0x10, 0x01, 0x52, 0x02, 0x08, 0x02)

    private fun TestScope.rig(timing: NativeAiTiming = NativeAiTiming()) = NativeAiRig(this, timing)

    private fun NativeAiRig.complete() {
        NativeAiDecoder { }.decode(streamComplete)?.let(session::onEvent)
        advance(0)
    }

    /** Wake at 0, his question at 0, the answer "answer" out at 800 and its end frame at 950 (magics 1..7). */
    private fun NativeAiRig.firstTurn() {
        wake()
        say(heard)
        endUtterance()
        advanceTo(950)
    }

    private val firstTurnFrames =
        listOf(
            sent(0, NativeAiFrames.enter(1)),
            sent(0, NativeAiFrames.heartbeat(2, 1)),
            sent(0, NativeAiFrames.ask(3, heard)),
            sent(800, NativeAiFrames.vadEnd(4)),
            sent(800, NativeAiFrames.analyse(5)),
            sent(800, NativeAiFrames.replyChunk(6, chunk)),
            sent(950, NativeAiFrames.replyEnd(7)),
        )

    private fun NativeAiRig.assertRearm(vararg lines: String) =
        assertEquals(lines.toList(), traces.filter { it.startsWith("nativeai: follow_up rearm=") })

    @Test
    fun `after STREAM_COMPLETE the window gets ENTER at once, then his follow-up words go out live as ASK`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(3_000)
            rig.complete()
            rig.advanceTo(3_500)
            rig.say("$heard $more")
            rig.advanceTo(6_000)
            val expected =
                firstTurnFrames +
                    listOf(
                        sent(2_000, NativeAiFrames.heartbeat(8, 2)),
                        sent(3_000, NativeAiFrames.enter(9)),
                        sent(3_500, NativeAiFrames.ask(10, more)),
                        sent(4_000, NativeAiFrames.heartbeat(11, 3)),
                        sent(6_000, NativeAiFrames.heartbeat(12, 4)),
                    )
            assertEquals(expected, rig.frames, "no second ENTER at the 4 s fallback")
            rig.assertRearm("nativeai: follow_up rearm=after_complete sent=ENTER delay_ms=0 via=stream_complete")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, more), rig.questions)
            rig.close()
        }

    @Test
    fun `the re-arm delay setting moves the ENTER after STREAM_COMPLETE`() =
        runTest {
            val rig = rig(NativeAiTiming(rearmDelayMs = 1_500))
            rig.firstTurn()
            rig.advanceTo(2_500)
            rig.complete()
            rig.advanceTo(3_999)
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            rig.advanceTo(4_000)
            assertEquals(sent(4_000, NativeAiFrames.enter(10)), rig.frames.last(), "ENTER after the 4000 ms beat")
            rig.assertRearm("nativeai: follow_up rearm=after_complete sent=ENTER delay_ms=1500 via=stream_complete")
            rig.close()
        }

    @Test
    fun `without STREAM_COMPLETE the ENTER goes 4 s after the answer's end frame, and only once`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(4_949)
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            rig.advanceTo(4_950)
            assertEquals(sent(4_950, NativeAiFrames.enter(10)), rig.frames.last())
            rig.advanceTo(5_500)
            rig.complete()
            rig.say("$heard $more")
            rig.advanceTo(9_000)
            val enters = rig.frames.count { it.hex.endsWith(ENTER_TAIL) }
            assertEquals(2, enters, "a late STREAM_COMPLETE or words re-arm again")
            assertEquals(sent(5_500, NativeAiFrames.ask(11, more)), rig.frames.single { it.at == 5_500L })
            rig.assertRearm("nativeai: follow_up rearm=after_complete sent=ENTER delay_ms=4000 via=fallback")
            rig.close()
        }

    @Test
    fun `with on_words the ENTER waits for his first real words and goes right before their ASK`() =
        runTest {
            val rig = rig(NativeAiTiming(followUpRearm = FollowUpRearm.ON_WORDS))
            rig.firstTurn()
            rig.advanceTo(3_000)
            rig.complete()
            rig.advanceTo(6_500)
            rig.say("$heard   ") // nothing but blanks after the answer: no word of his yet
            rig.advanceTo(7_000)
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) }, "ENTER before his words")
            rig.say("$heard $more")
            val tail = rig.frames.takeLast(2)
            assertEquals(listOf(sent(7_000, NativeAiFrames.enter(11)), sent(7_000, NativeAiFrames.ask(12, more))), tail)
            rig.assertRearm("nativeai: follow_up rearm=on_words sent=ENTER delay_ms=0 via=words")
            rig.close()
        }

    @Test
    fun `with after_complete his words before STREAM_COMPLETE take the ENTER first, nothing re-arms later`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(1_500)
            rig.say("$heard $more")
            assertEquals(
                listOf(sent(1_500, NativeAiFrames.enter(8)), sent(1_500, NativeAiFrames.ask(9, more))),
                rig.frames.takeLast(2),
            )
            rig.complete()
            rig.advanceTo(6_000)
            assertEquals(2, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            rig.assertRearm("nativeai: follow_up rearm=after_complete sent=ENTER delay_ms=0 via=words")
            rig.close()
        }

    @Test
    fun `with off no ENTER goes after the answer and his words go out as ASK`() =
        runTest {
            val rig = rig(NativeAiTiming(followUpRearm = FollowUpRearm.OFF))
            rig.firstTurn()
            rig.advanceTo(3_000)
            rig.complete()
            rig.advanceTo(6_000)
            rig.say("$heard $more")
            assertEquals(sent(6_000, NativeAiFrames.ask(11, more)), rig.frames.last())
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            rig.assertRearm()
            rig.close()
        }

    @Test
    fun `20 s with no follow-up stop the mic and the speech stream, the window keeps the answer, no EXIT`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(20_949)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(1, rig.audioActive)
            rig.advanceTo(20_950)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            assertTrue(rig.session.busy, "the window stays")
            assertEquals(0, rig.audioActive, "the mic and the speech stream are off")
            assertNull(rig.mic.holder, "the mic lease is free")
            rig.advanceTo(60_000)
            val beats = (2_000L..60_000L step 2_000L).toList()
            assertEquals(firstTurnFrames.size + 1 + beats.size, rig.frames.size, "${rig.shapes}")
            assertEquals(firstTurnFrames, rig.frames.take(firstTurnFrames.size))
            assertEquals(shape(4_950, NativeAiFrames.enter(0)), rig.shapes[firstTurnFrames.size + 2])
            val after = rig.frames.drop(firstTurnFrames.size).filterNot { it.at == 4_950L }
            assertEquals(beats, after.map { it.at }, "only the heartbeat goes on")
            val beatShapes = after.indices.map { bare(hex(NativeAiFrames.heartbeat(0, it + 2))) }
            assertEquals(beatShapes, after.map { bare(it.hex) })
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "the phone closed the window")
            assertEquals((1..rig.frames.size).toList(), rig.magics)
            assertEquals(listOf(true), rig.windows, "the 0xE0:12 window beat goes on")
            assertTrue("nativeai: follow_up timeout s=20 mic=off window=kept" in rig.traces, "${rig.traces}")
            assertTrue(rig.traces.none { it.startsWith("nativeai: end") })
            rig.close()
        }

    @Test
    fun `a wake after the timeout starts a fresh turn with ENTER, a new speech stream and the same heartbeat`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(30_500)
            val before = rig.frames.size
            rig.wake()
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(MicOwner.NATIVE_AI, rig.mic.holder)
            assertEquals(1, rig.audioActive, "a new speech stream")
            assertEquals(sent(30_500, NativeAiFrames.enter(before + 1)), rig.frames[before])
            rig.say(QUESTION)
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, QUESTION), rig.questions, "the new turn has only its own words")
            assertEquals(sent(30_500, NativeAiFrames.ask(before + 2, QUESTION)), rig.frames[before + 1])
            rig.advanceTo(32_000)
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertEquals((0L..32_000L step 2_000L).toList(), beats, "one heartbeat stream")
            rig.close()
        }

    @Test
    fun `a wake in the follow-up wait takes the place of the re-arm, nothing re-arms later`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(2_500)
            rig.wake()
            rig.advanceTo(3_000)
            rig.complete()
            rig.advanceTo(8_000)
            assertEquals(listOf(0L, 2_500L), rig.frames.filter { it.hex.endsWith(ENTER_TAIL) }.map { it.at })
            rig.assertRearm()
            rig.close()
        }

    @Test
    fun `a speech failure in the follow-up wait shows its error screen and nothing re-arms over it`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(2_500)
            rig.sttFailure.complete(NativeAiException(NativeAiFailure.SPEECH))
            rig.advance(0)
            rig.complete()
            rig.advanceTo(8_000)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            assertEquals(1, rig.frames.count { it.hex.startsWith(PROMPT_HEAD) })
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            assertFalse(rig.frames.any { it.hex.endsWith(EXIT_TAIL) })
            rig.close()
        }

    private companion object {
        private const val QUESTION = "новый вопрос"
        private const val PROMPT_HEAD = "0807"
        private const val HEARTBEAT_HEAD = "0809"
        private const val ENTER_TAIL = "1a020802"
        private const val EXIT_TAIL = "1a020803"
    }
}
