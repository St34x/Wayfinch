// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.430b, T1.461: the whole window on the fake glasses, frame by frame against the working references' bytes (the
 * unofficial local assistant and open-g2-hub): ENTER and a heartbeat at once, his words live as ASK,
 * VAD_INFO, ANALYSE (repeated while the agent works), REPLY chunks and the end frame, then the next turn in the same
 * window until the silence guard stops the mic (the window keeps the answer); and when a turn ends (silence, the guard,
 * no cap).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiSessionTest {
    private val heard = "который час"
    private val longAnswer = "Привет ".repeat(100) // 1300 bytes of UTF-8: three REPLY chunks

    private fun beat(
        at: Long,
        n: Int,
    ) = shape(at, NativeAiFrames.heartbeat(0, n))

    @Test
    fun `a full turn on the fake glasses sends the reference frames in order, then the window waits for the next`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agentDelayMs = 3_000
            rig.agent = { longAnswer }
            rig.wake()
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(MicOwner.NATIVE_AI, rig.mic.holder)
            rig.advanceTo(500)
            rig.say(heard)
            rig.advanceTo(900)
            rig.endUtterance()
            rig.advanceTo(1_700)
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            rig.advanceTo(4_700)
            assertEquals(NativeAiPhase.ANSWERING, rig.session.phase.value)
            rig.advanceTo(5_150)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value, "the window waits for his next words")
            assertEquals(1, rig.audioActive, "the mic stays armed after the answer")
            rig.advanceTo(25_149)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.advanceTo(25_150)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value, "20 s of silence stop the mic")
            assertTrue(rig.session.busy, "the window keeps the answer")
            val chunks = NativeAiFrames.replyChunks(longAnswer)
            assertEquals(3, chunks.size)
            val beats = (6_000L..24_000L step 2_000L).mapIndexed { i, at -> beat(at, 4 + i) }
            val expected =
                listOf(
                    shape(0, NativeAiFrames.enter(0)),
                    beat(0, 1),
                    shape(500, NativeAiFrames.ask(0, heard)),
                    shape(1_700, NativeAiFrames.vadEnd(0)),
                    shape(1_700, NativeAiFrames.analyse(0)),
                    beat(2_000, 2),
                    shape(3_700, NativeAiFrames.analyse(0)),
                    beat(4_000, 3),
                    shape(4_700, NativeAiFrames.replyChunk(0, chunks[0])),
                    shape(4_850, NativeAiFrames.replyChunk(0, chunks[1])),
                    shape(5_000, NativeAiFrames.replyChunk(0, chunks[2])),
                    shape(5_150, NativeAiFrames.replyEnd(0)),
                ) + beats.filter { it.first < 9_150 } + shape(9_150, NativeAiFrames.enter(0)) +
                    beats.filter { it.first > 9_150 }
            assertEquals(expected, rig.shapes, "the answer's end, the re-arm ENTER 4 s later, no EXIT")
            assertEquals((1..rig.frames.size).toList(), rig.magics, "a fresh magic per frame, from 1")
            assertEquals(listOf(heard), rig.questions)
            assertEquals(listOf(true), rig.windows, "the window heartbeat runs while the window is open")
            assertEquals(0, rig.audioActive)
            rig.session.onEvent(NativeAiEvent.Exit)
            rig.advance(0)
            assertEquals(listOf(true, false), rig.windows, "the window heartbeat runs from ENTER to the end")
            assertEquals(null, rig.mic.holder)
            assertEquals(0, rig.audioActive)
            assertEquals(0, rig.jobsLeft)
            rig.close()
        }

    @Test
    fun `two full turns in one window, the second with only its own words`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agent = { "ответ на $it" }
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800) // turn 1 ends, answer at once
            rig.advance(1_000)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.say("$heard и ещё") // the window's one stream: the whole text so far
            rig.endUtterance()
            rig.advance(800)
            rig.advance(1_000)
            assertEquals(listOf(heard, "и ещё"), rig.questions)
            val asks = rig.frames.filter { it.hex.startsWith(ASK_HEAD) }.map { bare(it.hex) }
            val more = "и ещё"
            val expected = listOf(NativeAiFrames.ask(0, heard), NativeAiFrames.ask(0, more)).map { bare(hex(it)) }
            assertEquals(expected, asks)
            assertEquals(2, rig.frames.count { it.hex.startsWith(VAD_HEAD) })
            assertEquals(2, rig.frames.count { bare(it.hex) == bare(hex(NativeAiFrames.replyEnd(0))) })
            val heads = rig.frames.map { it.hex }.filter { it.endsWith(ENTER_TAIL) || it.startsWith(ASK_HEAD) }
            val kinds = heads.map { if (it.startsWith(ASK_HEAD)) "ASK" else "ENTER" }
            assertEquals(listOf("ENTER", "ASK", "ENTER", "ASK"), kinds, "ENTER again before the second words")
            assertEquals(1, rig.audioMax, "one mic stream for the whole window")
            assertTrue(rig.session.busy)
            rig.session.onDoubleTap()
            rig.close()
        }

    @Test
    fun `his words go out live, the whole text each time, at most one ASK every 500 ms`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advanceTo(100)
            rig.say("раз")
            rig.advanceTo(200)
            rig.say("раз два")
            rig.advanceTo(300)
            rig.say("раз два три")
            rig.advanceTo(700)
            rig.say("раз два три четыре")
            rig.advanceTo(750)
            rig.endUtterance()
            rig.advanceTo(2_000)
            val asks = rig.frames.filter { it.hex.startsWith(ASK_HEAD) }
            val expected =
                listOf(
                    shape(100, NativeAiFrames.ask(0, "раз")),
                    shape(600, NativeAiFrames.ask(0, "раз два три")),
                    shape(1_100, NativeAiFrames.ask(0, "раз два три четыре")),
                )
            assertEquals(expected, asks.map { it.at to bare(it.hex) })
            assertEquals(listOf("раз два три четыре"), rig.questions)
            val vad = rig.frames.single { it.hex.startsWith(VAD_HEAD) }
            assertEquals(1_550L, vad.at, "VAD_INFO when the pause after his last words is over")
            rig.close()
        }

    @Test
    fun `the heartbeat and ANALYSE never stop while the agent works, magics stay fresh across the wrap`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agentDelayMs = 700_000
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advanceTo(600_000)
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertEquals((0L..600_000L step 2_000L).toList(), beats)
            val analyses = rig.frames.filter { it.hex.startsWith(ANALYSE_HEAD) }.map { it.at }
            assertEquals((800L..600_000L step 2_000L).toList(), analyses)
            val magics = rig.magics
            assertTrue(magics.size > 600)
            assertEquals(1, magics.first(), "ENTER takes a fresh magic, not the WAKE_UP's ${NativeAiRig.MAGIC}")
            magics.zipWithNext().forEach { (a, b) -> assertEquals(if (a == 255) 1 else a + 1, b, "after $a") }
            assertTrue(0 !in magics)
            rig.close()
        }

    @Test
    fun `with continue_after_reply off the answer holds for the reading time, then the phone sends EXIT`() =
        runTest {
            val rig = NativeAiRig(this, NativeAiTiming(continueAfterReply = false, replyHoldMs = 8_000))
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800) // REPLY and its end at 800, 950
            rig.advance(150)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            assertEquals(0, rig.audioActive, "no audio while the answer is read")
            rig.advanceTo(8_949)
            assertTrue(rig.session.busy)
            rig.advanceTo(8_950)
            assertFalse(rig.session.busy)
            assertEquals(shape(8_950, NativeAiFrames.exit(0)), rig.shapes.last())
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L, 8_000L), beats, "the heartbeat runs through the hold")
            rig.close()
        }

    @Test
    fun `the silence guard after an answer is the setting follow_up_silence_s`() =
        runTest {
            val rig = NativeAiRig(this, NativeAiTiming(followUpSilenceMs = 5_000))
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800 + 150) // the answer and its end frame are out at 950
            rig.advanceTo(5_949)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.advanceTo(5_950)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            assertTrue(rig.session.busy, "the window stays")
            assertEquals(0, rig.audioActive)
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) })
            assertTrue("nativeai: follow_up timeout s=5 mic=off window=kept" in rig.traces, "${rig.traces}")
            rig.close()
        }

    @Test
    fun `the window heartbeat setting off never opens the 0xE0 beat`() =
        runTest {
            val rig = NativeAiRig(this, NativeAiTiming(windowPageBeat = false))
            rig.wake()
            rig.session.onDoubleTap()
            assertEquals(listOf(false), rig.windows)
            rig.close()
        }

    @Test
    fun `words inside the silence pause keep the turn open and the last words are asked`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advanceTo(500)
            rig.say("который")
            rig.advanceTo(900)
            rig.endUtterance()
            rig.advanceTo(1_300)
            rig.say(heard)
            rig.advanceTo(1_500)
            rig.endUtterance()
            rig.advanceTo(2_299)
            assertTrue(rig.frames.none { it.hex.startsWith(VAD_HEAD) })
            rig.advanceTo(2_300)
            assertTrue(shape(2_300, NativeAiFrames.vadEnd(0)) in rig.shapes, "the turn ends when the pause ends")
            assertEquals(listOf(heard), rig.questions)
            rig.close()
        }

    @Test
    fun `an end of utterance with no words is not a turn end`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advanceTo(500)
            rig.endUtterance()
            rig.advanceTo(5_000)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(emptyList<String>(), rig.questions)
            rig.close()
        }

    @Test
    fun `the inactivity guard closes the turn after 15 s with no speech, with EXIT and no question`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advanceTo(14_999)
            assertTrue(rig.session.busy)
            rig.advanceTo(15_000)
            val beats = (0..7).map { beat(2_000L * it, it + 1) }
            val expected = listOf(shape(0, NativeAiFrames.enter(0))) + beats + shape(15_000, NativeAiFrames.exit(0))
            assertEquals(expected, rig.shapes)
            assertFalse(rig.session.busy)
            assertEquals(emptyList<String>(), rig.questions)
            assertTrue(rig.frames.none { it.hex.startsWith(PROMPT_HEAD) }, "no words is no error screen")
            assertEquals(0, rig.audioActive)
            rig.close()
        }

    @Test
    fun `words but no end of utterance for 15 s are asked as spoken`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advanceTo(1_000)
            rig.say(heard)
            rig.advanceTo(15_999)
            assertEquals(emptyList<String>(), rig.questions)
            rig.advanceTo(16_000)
            assertEquals(listOf(heard), rig.questions)
            rig.close()
        }

    @Test
    fun `no length cap while words keep arriving`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            val tenMinutes = 600_000L
            var step = 0
            while (rig.now < tenMinutes) {
                rig.advance(5_000)
                rig.say("слово ${step++}")
            }
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(emptyList<String>(), rig.questions)
            assertEquals(1, rig.audioActive)
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf("слово ${step - 1}"), rig.questions)
            rig.close()
        }

    @Test
    fun `a wake in the hold after an answer is a new turn on the same heartbeat`() =
        runTest {
            val rig = NativeAiRig(this, NativeAiTiming(continueAfterReply = false))
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800 + 150)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            rig.wake()
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.say("и ещё")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, "и ещё"), rig.questions)
            rig.advance(5_000)
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertEquals(listOf(0L, 2_000L, 4_000L, 6_000L), beats, "one heartbeat stream, every 2 s")
            rig.close()
        }

    @Test
    fun `a second wake while listening or thinking changes nothing`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agentDelayMs = 5_000
            rig.wake()
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800)
            rig.wake()
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            assertEquals(1, rig.audioMax)
            rig.close()
        }

    private companion object {
        /** Field 1 opens every frame: `08 <cmd>`. */
        private const val VAD_HEAD = "0802"
        private const val ASK_HEAD = "0803"
        private const val ANALYSE_HEAD = "0804"
        private const val PROMPT_HEAD = "0807"
        private const val HEARTBEAT_HEAD = "0809"
        private const val ENTER_TAIL = "1a020802"
        private const val EXIT_TAIL = "1a020803"
    }
}
