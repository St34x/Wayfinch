// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import app.hudcompanion.glasses.gate.NativeAiPrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A session on hand-made ports: the speech stream and the glasses are the test's own, the mic never sends audio. */
@OptIn(ExperimentalCoroutinesApi::class)
private class EdgeFixture(
    private val test: TestScope,
    speech: NativeAiSpeech,
    glasses: NativeAiGlasses,
) {
    val mic = MicLease()
    val traces = mutableListOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(test.testScheduler))
    private val ports =
        NativeAiPorts(glasses, { flow { awaitCancellation() } }, speech, { "answer" })
    val session = NativeAiSession(ports, NativeAiEnv({ test.currentTime }, { traces += it }, mic), scope)

    fun wake() {
        session.onEvent(NativeAiEvent.WakeUp(NativeAiRig.MAGIC))
        test.runCurrent()
    }

    fun advance(ms: Long) {
        test.advanceTimeBy(ms)
        test.runCurrent()
    }
}

/** A glasses port that takes every frame and keeps [keep] of its hex. */
private fun recorder(
    into: MutableList<String>,
    keep: (String) -> String,
) = NativeAiGlasses { frame ->
    into += keep(hex(frame))
    true
}

/** T1.430b QA: the failures and abuse the first tests do not reach (QA 2026-11-14). */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiSessionEdgeTest {
    private val heard = "который час"
    private val longAnswer = "Привет ".repeat(100) // three REPLY chunks

    private fun assertQuiet(rig: NativeAiRig) {
        val count = rig.frames.size
        rig.advance(120_000)
        assertEquals(count, rig.frames.size, "a frame left after the session ended")
        assertFalse(rig.session.busy)
        assertEquals(NativeAiPhase.IDLE, rig.session.phase.value)
        assertNull(rig.mic.holder)
        assertEquals(0, rig.audioActive)
        assertEquals(0, rig.jobsLeft, "a job of the ended session is left")
    }

    private fun NativeAiRig.askAndWait(ms: Long) {
        say(heard)
        endUtterance()
        advance(ms)
    }

    @Test
    fun `a reply chunk that does not leave ends the session as link loss with no more chunks and no EXIT`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agent = { longAnswer }
            rig.wake()
            rig.askAndWait(800 + 150) // chunk 1 at 800, chunk 2 at 950, chunk 3 is due at 1100
            assertEquals(NativeAiPhase.ANSWERING, rig.session.phase.value)
            rig.linkUp = false
            rig.advance(1_000)
            assertEquals(2, rig.frames.count { it.hex.startsWith(REPLY_HEAD) }, "chunks after the loss")
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "EXIT left over a dead link")
            assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") }, rig.traces.toString())
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `link loss in every phase leaves no frame, no job, no mic and no late answer`() =
        runTest {
            val listening = { rig: NativeAiRig -> rig.wake() }
            val thinking = { rig: NativeAiRig ->
                rig.agentDelayMs = 60_000
                rig.wake()
                rig.askAndWait(800)
            }
            val answering = { rig: NativeAiRig ->
                rig.agent = { longAnswer }
                rig.wake()
                rig.askAndWait(800 + 150)
            }
            val holding = { rig: NativeAiRig ->
                rig.wake()
                rig.askAndWait(800 + 150)
            }
            val followUp = { rig: NativeAiRig ->
                rig.wake()
                rig.askAndWait(800 + 150 + 1_000)
            }
            val phases =
                listOf(
                    Triple(NativeAiPhase.LISTENING, NativeAiTiming(), listening),
                    Triple(NativeAiPhase.THINKING, NativeAiTiming(), thinking),
                    Triple(NativeAiPhase.ANSWERING, NativeAiTiming(), answering),
                    Triple(NativeAiPhase.HOLDING, NativeAiTiming(continueAfterReply = false), holding),
                    Triple(NativeAiPhase.LISTENING, NativeAiTiming(), followUp),
                )
            phases.forEach { (phase, timing, drive) ->
                val rig = NativeAiRig(this, timing)
                drive(rig)
                assertEquals(phase, rig.session.phase.value)
                rig.linkUp = false
                rig.session.onLinkLost()
                rig.advance(0)
                assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") }, "$phase: ${rig.traces}")
                assertQuiet(rig)
                rig.close()
            }
        }

    @Test
    fun `a link that is dead at WAKE_UP never starts a session or holds the mic`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.linkUp = false
            rig.wake()
            assertFalse(rig.session.busy)
            assertNull(rig.mic.holder)
            assertEquals(0, rig.audioMax, "the mic was armed for a session that never opened")
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `a storm of WAKE_UP in every busy phase keeps one ENTER, one heartbeat and one audio stream`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agentDelayMs = 3_000
            rig.agent = { longAnswer }
            rig.wake()
            repeat(STORM) { rig.wake() }
            rig.advance(500)
            repeat(STORM) { rig.wake() }
            rig.askAndWait(800) // ASK at 1300, the agent answers at 4300
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            repeat(STORM) { rig.wake() }
            rig.advance(3_000 + 100)
            assertEquals(NativeAiPhase.ANSWERING, rig.session.phase.value)
            repeat(STORM) { rig.wake() }
            rig.advance(500)
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value, "the answer is out, the window waits")
            assertEquals(1, rig.frames.count { it.hex.endsWith(ENTER_TAIL) }, "ENTER sent again by a storm")
            repeat(STORM) { rig.wake() } // in the follow-up wait the first re-opens the window, the rest are ignored
            assertEquals(NativeAiPhase.LISTENING, rig.session.phase.value)
            rig.say("и ещё")
            rig.endUtterance()
            rig.advance(800)
            assertEquals(listOf(heard, "и ещё"), rig.questions)
            assertEquals(2, rig.frames.count { it.hex.endsWith(ENTER_TAIL) })
            assertEquals(1, rig.audioMax)
            val beats = rig.frames.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at }
            assertTrue(beats.all { it % 2_000 == 0L } && beats.distinct() == beats, "two heartbeat streams: $beats")
            rig.session.onDoubleTap()
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `a speech stream of blank words that never ends does not keep the guard from firing`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            repeat(14) {
                rig.advance(1_000)
                rig.say("   ")
            }
            rig.advance(999)
            assertTrue(rig.session.busy)
            rig.advance(1)
            assertFalse(rig.session.busy)
            assertEquals(emptyList<String>(), rig.questions)
            val lastFrame = rig.frames.last()
            assertTrue(lastFrame.hex.endsWith(EXIT_TAIL))
            assertQuiet(rig)
            rig.close()
        }

    @Test
    fun `a speech stream that completes asks the words at once, or ends with EXIT when there were none`() =
        runTest {
            val heads = mutableListOf<String>()
            val withWords = NativeAiSpeech { flow { emit(SttEvent.Words(heard)) } }
            val words = EdgeFixture(this, withWords, recorder(heads) { it.take(4) })
            words.wake()
            assertTrue(heads.contains(ASK_HEAD), "a finished stream with words is asked at once: $heads")
            words.session.onDoubleTap()
            val all = mutableListOf<String>()
            val none = EdgeFixture(this, { emptyFlow() }, recorder(all) { it })
            none.wake()
            assertFalse(none.session.busy)
            assertEquals(ENTER_TAIL, all.first().takeLast(8))
            assertEquals(listOf(HEARTBEAT_HEAD), all.drop(1).dropLast(1).map { it.take(4) }, "the beat at ENTER")
            assertEquals(EXIT_TAIL, all.last().takeLast(8))
            assertNull(none.mic.holder)
        }

    @Test
    fun `stop and every other end call after the first end change nothing`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advance(3_000)
            rig.session.stop()
            assertTrue(rig.mic.acquire(MicOwner.OWN_TALK), "the mic is free after the first stop")
            val frames = rig.frames.size
            rig.session.stop()
            rig.session.onDoubleTap()
            rig.session.onLinkLost()
            rig.session.onEvent(NativeAiEvent.Exit)
            rig.advance(1)
            assertEquals(frames, rig.frames.size)
            assertEquals(1, rig.frames.count { it.hex.endsWith(EXIT_TAIL) })
            assertEquals(1, rig.traces.count { it.startsWith("nativeai: end") }, rig.traces.toString())
            assertEquals(MicOwner.OWN_TALK, rig.mic.holder, "a later stop took the mic from its new owner")
            rig.close()
        }

    @Test
    fun `the message of a port exception never reaches a trace line or a frame`() =
        runTest {
            val secret = "секрет"
            val failing = IllegalStateException("секрет в сообщении")
            val listening = NativeAiRig(this)
            listening.wake()
            listening.say(heard)
            listening.sttFailure.complete(failing)
            listening.advance(0)
            val agentFails = NativeAiRig(this)
            agentFails.agent = { throw failing }
            agentFails.wake()
            agentFails.askAndWait(800)
            listOf(listening, agentFails).forEach { rig ->
                assertTrue(rig.traces.any { it.contains("error prompt=") }, "no error trace: ${rig.traces}")
                assertTrue(rig.traces.none { it.contains(secret) }, rig.traces.toString())
                assertTrue(rig.frames.none { it.hex.contains(hex(secret.toByteArray())) }, "message in a frame")
                rig.session.onDoubleTap()
                rig.close()
            }
        }

    @Test
    fun `the error trace names the class of an own exception, never its message`() =
        runTest {
            val failing = IllegalStateException("секрет в сообщении")
            val agentFails = NativeAiRig(this)
            agentFails.agent = { throw failing }
            agentFails.wake()
            agentFails.askAndWait(800)
            assertTrue(
                agentFails.traces.contains("nativeai: error prompt=8 cause=IllegalStateException"),
                agentFails.traces.toString(),
            )
            val ported = NativeAiRig(this)
            ported.agent = { throw NativeAiException(NativeAiFailure.NETWORK) }
            ported.wake()
            ported.askAndWait(800)
            assertTrue(
                ported.traces.contains("nativeai: error prompt=1 cause=NativeAiException"),
                ported.traces.toString(),
            )
            listOf(agentFails, ported).forEach { rig ->
                assertTrue(rig.traces.none { it.contains("секрет") }, rig.traces.toString())
                rig.session.onDoubleTap()
                rig.close()
            }
        }

    @Test
    fun `a speech stream that fails after words shows PROMPT 7 and never asks the agent`() =
        runTest {
            val frames = mutableListOf<String>()
            val speech =
                NativeAiSpeech {
                    flow<SttEvent> {
                        emit(SttEvent.Words(heard))
                        error("provider broke")
                    }
                }
            val rig = EdgeFixture(this, speech, recorder(frames) { it })
            rig.wake()
            rig.advance(0)
            val ruled = bare(hex(NativeAiFrames.prompt(NativeAiRig.MAGIC, NativeAiPrompt.ASR_SERVER_ERR)))
            assertEquals(ruled, bare(frames.last()))
            val wentOn = frames.filter { it.startsWith(ANALYSE_HEAD) || it.startsWith(VAD_HEAD) }
            assertEquals(emptyList<String>(), wentOn, "a failed stream went on")
            assertEquals(NativeAiPhase.HOLDING, rig.session.phase.value)
            rig.session.stop()
            assertNull(rig.mic.holder)
        }

    private companion object {
        private const val STORM = 50
        private const val REPLY_HEAD = "0805"
        private const val HEARTBEAT_HEAD = "0809"
        private const val ASK_HEAD = "0803"
        private const val ANALYSE_HEAD = "0804"
        private const val VAD_HEAD = "0802"
        private const val ENTER_TAIL = "1a020802"
        private const val EXIT_TAIL = "1a020803"
    }
}
