// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The follow-up wait after an answer (operator decisions 2026-11-18, the APK 5901 log): only a real phrase keeps it
 * open or becomes the next question (a final token, or 2 words, or 2 letters after the filler filter), a capture below
 * that is dropped, words he said while the agent thought never become the next question, `voice.follow_up_silence_s`
 * 0 is Never, and the timeout keeps the window (no EXIT; a press still starts a turn).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiFollowUpFilterTest {
    private val heard = "который час"
    private val more = "и ещё"

    private fun TestScope.rig(timing: NativeAiTiming = NativeAiTiming()) = NativeAiRig(this, timing)

    /** Wake at 0, his question at 0, the answer out at 800 and its end frame at 950: the follow-up wait starts. */
    private fun NativeAiRig.firstTurn() {
        wake()
        say(heard)
        endUtterance()
        advanceTo(950)
    }

    private fun NativeAiRig.asks(after: Long) = frames.filter { it.at > after && it.hex.startsWith(ASK_HEAD) }

    /** Words as the provider sends them, with [settled] = the part it already made final. */
    private fun NativeAiRig.say(
        text: String,
        settled: String,
    ) {
        stt.tryEmit(SttEvent.Words(text, settled))
        advance(0)
    }

    @Test
    fun `noise read as one short changing non-final token never extends the wait, asks nothing, the window stays`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            listOf(5_000L to "a", 9_000L to "м", 13_000L to "a", 19_000L to "o").forEach { (at, noise) ->
                rig.advanceTo(at)
                rig.say("$heard $noise", settled = heard)
            }
            rig.advanceTo(20_949)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.advanceTo(20_950)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value, "the noise moved the 20 s guard")
            assertEquals(listOf(heard), rig.questions)
            assertEquals(emptyList<SentFrame>(), rig.asks(950), "a noise token went to the window as ASK")
            assertTrue("nativeai: ignored reason=noise n=4" in rig.traces, "${rig.traces}")
            assertTrue("nativeai: follow_up timeout s=20 mic=off window=kept" in rig.traces)
            rig.advanceTo(40_000)
            assertTrue(rig.session.busy, "the window stays after the timeout")
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "the phone sent EXIT")
            assertEquals(0, rig.audioActive, "no audio goes to the speech provider after the timeout")
            val before = rig.frames.size
            rig.wake()
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value, "a press after the timeout starts a turn")
            assertEquals(sent(40_000, NativeAiFrames.enter(before + 1)), rig.frames[before])
            rig.close()
        }

    @Test
    fun `a final short token holds the wait until its end of utterance, then it is dropped and asks nothing`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(10_000)
            rig.say("$heard и", settled = "$heard и")
            rig.endUtterance()
            rig.advanceTo(10_800)
            assertEquals(listOf(heard), rig.questions, "a sub-minimum utterance reached the agent")
            assertTrue("nativeai: dropped short utterance words=1 chars=1" in rig.traces, "${rig.traces}")
            rig.advanceTo(20_949)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.advanceTo(20_950)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value, "the dropped text extended the wait")
            rig.close()
        }

    @Test
    fun `a final short token keeps the wait open past its guard while it is still being said`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(19_000)
            rig.say("$heard и", settled = "$heard и")
            rig.advanceTo(21_000)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value, "a final token is a real phrase")
            rig.say("$heard $more")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, more), rig.questions)
            rig.close()
        }

    @Test
    fun `two words after the answer are a real phrase and become the next question`() =
        runTest {
            val rig = rig()
            rig.firstTurn()
            rig.advanceTo(6_000)
            rig.say("$heard $more", settled = heard)
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, more), rig.questions)
            rig.close()
        }

    @Test
    fun `words he says while the agent thinks never become the next question`() =
        runTest {
            val rig = rig().apply { agentDelayMs = 3_000 }
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advanceTo(1_500)
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            rig.say("$heard и ещё одно")
            rig.advanceTo(2_000)
            rig.endUtterance()
            rig.advanceTo(10_000)
            assertEquals(listOf(heard), rig.questions, "the tail he said while the agent thought was asked")
            assertTrue("nativeai: drained 3 stale words events=2" in rig.traces, "${rig.traces}")
            assertEquals(emptyList<SentFrame>(), rig.asks(3_950), "the stale words went to the window as ASK")
            rig.say("$heard и ещё одно новый вопрос")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, "новый вопрос"), rig.questions, "the next turn has only its own words")
            rig.close()
        }

    @Test
    fun `follow-up silence 0 is Never - the wait has no timeout and a later phrase is still the next turn`() =
        runTest {
            val rig = rig(NativeAiTiming(followUpSilenceMs = 0))
            rig.firstTurn()
            rig.advanceTo(600_000)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            assertEquals(1, rig.audioActive, "the speech stream still listens")
            assertTrue("nativeai: follow_up wait_ms=never" in rig.traces, "${rig.traces}")
            assertTrue(rig.traces.none { it.startsWith("nativeai: follow_up timeout") })
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) })
            rig.say("$heard $more")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, more), rig.questions)
            rig.close()
        }

    private companion object {
        private const val ASK_HEAD = "0803"
        private const val EXIT_TAIL = "1a020803"
    }
}
