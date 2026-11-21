// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import app.hudcompanion.glasses.gate.NativeAiPrompt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The magic every frame of the rig's turn echoes. */
private const val M = NativeAiRig.MAGIC

/** T1.430b: what ends a session (link, glasses, double tap, stop), the error screens, the one mic owner. */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiSessionEndTest {
    private val heard = "который час"

    private fun TestScope.rigInAnswerWait(): NativeAiRig {
        val rig = NativeAiRig(this)
        rig.agentDelayMs = 60_000
        rig.wake()
        rig.say(heard)
        rig.endUtterance()
        rig.advance(800)
        return rig
    }

    private fun assertQuiet(rig: NativeAiRig) {
        val count = rig.frames.size
        rig.advance(120_000)
        assertEquals(count, rig.frames.size, "a frame left after the session ended")
        assertFalse(rig.session.busy)
        assertEquals(null, rig.mic.holder)
        assertEquals(0, rig.audioActive)
        assertEquals(0, rig.jobsLeft, "a job of the ended session is left")
    }

    @Test
    fun `a double tap sends EXIT once and ends everything`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.say(heard)
            rig.advance(3_000)
            rig.session.onDoubleTap()
            rig.advance(0)
            assertEquals(1, rig.frames.count { it.hex.endsWith(EXIT_TAIL) })
            assertEquals(NativeAiPhase.IDLE, rig.session.phase.value)
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `link loss ends the session with no frame and no heartbeat`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advance(5_000)
            val before = rig.frames.size
            rig.linkUp = false
            rig.session.onLinkLost()
            rig.advance(0)
            assertEquals(before, rig.frames.size)
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `a frame that does not leave counts as link loss`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.linkUp = false
            rig.advance(2_000) // the heartbeat does not leave
            assertFalse(rig.session.busy)
            assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") })
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `EXIT from the glasses ends the session without answering with a frame`() =
        runTest {
            val rig = rigInAnswerWait()
            val before = rig.frames.size
            rig.session.onEvent(NativeAiEvent.Exit)
            rig.advance(0)
            assertEquals(before, rig.frames.size)
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `stop in the middle of the reply chunks sends EXIT and no more chunks`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agent = { "Привет ".repeat(100) }
            rig.wake()
            rig.say(heard)
            rig.endUtterance()
            rig.advance(800 + 150) // first and second chunk are out, the third is due at 1100
            rig.session.stop()
            rig.advance(1_000)
            val last = rig.frames.last().hex
            assertTrue(last.endsWith(EXIT_TAIL), "EXIT closes the session")
            assertEquals(2, rig.frames.count { it.hex.startsWith("0805") }, "chunks after the stop")
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `EXIT from the glasses while he speaks, mid-reply or in the follow-up wait stops everything with no frame`() =
        runTest {
            val speaking = { rig: NativeAiRig ->
                rig.wake()
                rig.say(heard)
            }
            val midReply = { rig: NativeAiRig ->
                rig.agent = { "Привет ".repeat(100) }
                rig.wake()
                rig.say(heard)
                rig.endUtterance()
                rig.advance(800) // the first chunk is out, the second is due at 950
            }
            val followUp = { rig: NativeAiRig ->
                rig.wake()
                rig.say(heard)
                rig.endUtterance()
                rig.advance(800 + 150 + 3_000) // the answer is out; the window waits for the next words
            }
            listOf(speaking, midReply, followUp).forEach { drive ->
                val rig = NativeAiRig(this)
                drive(rig)
                assertTrue(rig.session.busy)
                val before = rig.frames.size
                rig.session.onEvent(NativeAiEvent.Exit)
                rig.advance(0)
                assertEquals(before, rig.frames.size, "the phone answered the glasses' EXIT with a frame")
                assertEquals(listOf(true, false), rig.windows, "the 0xE0:12 window beat stops with the window")
                assertQuiet(rig)
                rig.close()
            }
        }

    @Test
    fun `a stale heartbeat never runs into the next session`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.session.onDoubleTap()
            rig.advance(100)
            rig.wake()
            rig.advance(10_000)
            val beats = rig.frames.filter { it.hex.startsWith("0809") }
            val expected = listOf(0L, 100L, 2_100L, 4_100L, 6_100L, 8_100L, 10_100L)
            assertEquals(expected, beats.map { it.at }, "one beat at each wake, then every 2 s of the second only")
            rig.close()
        }

    private fun promptAfterWords(rig: NativeAiRig): String = bare(rig.frames.last { it.hex.startsWith("0807") }.hex)

    @Test
    fun `speech failures map to PROMPT 1 and 7`() =
        runTest {
            val net = NativeAiRig(this)
            net.wake()
            net.sttFailure.complete(NativeAiException(NativeAiFailure.NETWORK))
            net.advance(0)
            assertEquals(bare(hex(NativeAiFrames.prompt(M, NativeAiPrompt.NETWORK_ERR))), promptAfterWords(net))
            val asr = NativeAiRig(this)
            asr.wake()
            asr.sttFailure.complete(IllegalStateException("provider broke"))
            asr.advance(0)
            assertEquals(bare(hex(NativeAiFrames.prompt(M, NativeAiPrompt.ASR_SERVER_ERR))), promptAfterWords(asr))
            assertEquals(NativeAiPhase.HOLDING, asr.session.phase.value)
            listOf(net, asr).forEach { it.close() }
        }

    @Test
    fun `agent failures map to PROMPT 1 3 and 8, a blank answer is 8`() =
        runTest {
            val cases =
                listOf(
                    NativeAiException(NativeAiFailure.NETWORK) to NativeAiPrompt.NETWORK_ERR,
                    NativeAiException(NativeAiFailure.SERVER) to NativeAiPrompt.SERVER_ERR,
                    NativeAiException(NativeAiFailure.AGENT) to NativeAiPrompt.AI_SERVER_ERR,
                    IllegalStateException("agent broke") to NativeAiPrompt.AI_SERVER_ERR,
                )
            cases.forEach { (failure, prompt) ->
                val rig = NativeAiRig(this)
                rig.agent = { throw failure }
                rig.wake()
                rig.say(heard)
                rig.endUtterance()
                rig.advance(800)
                assertEquals(bare(hex(NativeAiFrames.prompt(M, prompt))), promptAfterWords(rig), failure.toString())
                rig.close()
            }
            val blank = NativeAiRig(this)
            blank.agent = { "  " }
            blank.wake()
            blank.say(heard)
            blank.endUtterance()
            blank.advance(800)
            assertEquals(bare(hex(NativeAiFrames.prompt(M, NativeAiPrompt.AI_SERVER_ERR))), promptAfterWords(blank))
            blank.close()
        }

    @Test
    fun `after an error screen the session holds with no time limit until the glasses send EXIT`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.sttFailure.complete(NativeAiException(NativeAiFailure.NETWORK))
            rig.advance(ONE_HOUR_MS)
            assertTrue(rig.session.busy)
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "the phone closed the error screen on a timer")
            val sent = rig.frames.size
            rig.session.onEvent(NativeAiEvent.Exit)
            assertEquals(sent, rig.frames.size, "the glasses closed the window: the phone sends no EXIT back")
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `one mic owner - an own talk keeps the mic and the wake word is ignored`() =
        runTest {
            val rig = NativeAiRig(this)
            assertTrue(rig.mic.acquire(MicOwner.OWN_TALK))
            rig.wake()
            assertFalse(rig.session.busy)
            assertEquals(emptyList<SentFrame>(), rig.frames)
            assertEquals(MicOwner.OWN_TALK, rig.mic.holder)
            rig.mic.release(MicOwner.OWN_TALK)
            rig.wake()
            assertEquals(MicOwner.NATIVE_AI, rig.mic.holder)
            assertFalse(rig.mic.acquire(MicOwner.OWN_TALK))
            rig.session.stop()
            assertTrue(rig.mic.acquire(MicOwner.OWN_TALK))
            rig.close()
        }

    @Test
    fun `no word of the speech or the answer reaches a trace line`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agent = { "секретный ответ" }
            rig.wake()
            rig.say("секретная речь")
            rig.endUtterance()
            rig.advance(800)
            rig.session.onDoubleTap()
            rig.sttFailure.complete(IllegalStateException("секретная речь"))
            assertTrue(rig.traces.isNotEmpty())
            assertTrue(rig.traces.none { it.contains("секрет") }, rig.traces.toString())
            rig.close()
        }

    private companion object {
        /** The CTRL sub-message `{1: 3}` (EXIT) closes the frame: `1a 02 08 03`. */
        const val EXIT_TAIL = "1a020803"
        const val ONE_HOUR_MS = 3_600_000L
    }
}
