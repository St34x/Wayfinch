// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * T1.430b hardening (QA finding 1, security I1): a glasses port that THROWS instead of returning false counts as a
 * frame that did not leave. The mic lease is freed, the session is idle, no job is left, no frame comes later, and
 * the message of the exception reaches no trace and no frame.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiPortFailureTest {
    private val heard = "который час"
    private val longAnswer = "Привет ".repeat(100) // three REPLY chunks

    private fun NativeAiRig.askAndWait(ms: Long) {
        say(heard)
        endUtterance()
        advance(ms)
    }

    /** The session is over and quiet: no mic, no job, no audio, no later frame, and no message of the port anywhere. */
    private fun assertEndedQuietly(rig: NativeAiRig) {
        val count = rig.frames.size
        rig.advance(120_000)
        assertEquals(count, rig.frames.size, "a frame left after the session ended: ${rig.frames}")
        assertFalse(rig.session.busy)
        assertEquals(NativeAiPhase.IDLE, rig.session.phase.value)
        assertNull(rig.mic.holder, "the mic lease is still held")
        assertEquals(0, rig.audioActive)
        assertEquals(0, rig.jobsLeft, "a job of the ended session is left")
        assertEquals(1, rig.traces.count { it.startsWith("nativeai: end") }, rig.traces.toString())
        assertTrue(rig.traces.none { it.contains(PORT_MESSAGE) }, "port message in a trace: ${rig.traces}")
        val secret = hex(PORT_MESSAGE.toByteArray())
        assertTrue(rig.frames.none { it.hex.contains(secret) }, "port message in a frame")
    }

    /** A later session works: the mic is free for another owner and a new WAKE_UP opens a session again. */
    private fun assertUsableAgain(rig: NativeAiRig) {
        rig.throwOn = { false }
        assertTrue(rig.mic.acquire(MicOwner.OWN_TALK), "the mic is not free for another owner")
        rig.mic.release(MicOwner.OWN_TALK)
        rig.wake()
        assertTrue(rig.session.busy)
        assertEquals(MicOwner.NATIVE_AI, rig.mic.holder)
        rig.session.onDoubleTap()
        assertNull(rig.mic.holder)
    }

    @Test
    fun `a glasses port that throws on ENTER never opens the session and never holds the mic`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.throwOn = { it.endsWith(ENTER_TAIL) }
            rig.wake()
            assertEquals(emptyList<SentFrame>(), rig.frames, "a frame that threw was recorded as sent")
            assertEquals(0, rig.audioMax, "the mic was armed for a session that never opened")
            assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") }, rig.traces.toString())
            assertEndedQuietly(rig)
            assertUsableAgain(rig)
            rig.close()
        }

    @Test
    fun `a glasses port that throws on a heartbeat ends the session as link loss`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.advance(2_000) // the beat at ENTER and the first periodic one leave
            assertEquals(2, rig.frames.count { it.hex.startsWith(HEARTBEAT_HEAD) })
            rig.throwOn = { it.startsWith(HEARTBEAT_HEAD) }
            rig.advance(2_000) // the next one throws
            val beats = rig.frames.count { it.hex.startsWith(HEARTBEAT_HEAD) }
            assertEquals(2, beats, "a heartbeat that threw was recorded")
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "EXIT sent after a failed link")
            assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") }, rig.traces.toString())
            assertEndedQuietly(rig)
            assertUsableAgain(rig)
            rig.close()
        }

    @Test
    fun `a glasses port that throws on a reply chunk stops the chunks and ends the session`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agent = { longAnswer }
            var chunks = 0
            rig.throwOn = { it.startsWith(REPLY_HEAD) && chunks++ >= 1 } // the second chunk throws
            rig.wake()
            rig.askAndWait(800 + 150 + 150) // chunks due at 800, 950, 1100
            assertEquals(1, rig.frames.count { it.hex.startsWith(REPLY_HEAD) }, "chunks after the one that threw")
            assertEquals(2, chunks, "the third chunk was tried after the second threw")
            assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "EXIT sent after a failed link")
            assertTrue(rig.traces.any { it.contains("reason=LINK_LOST") }, rig.traces.toString())
            assertEndedQuietly(rig)
            assertUsableAgain(rig)
            rig.close()
        }

    @Test
    fun `a glasses port that throws on the closing EXIT still frees the mic and ends the session`() =
        runTest {
            val ends =
                mapOf<String, (NativeAiRig) -> Unit>(
                    "double tap" to { rig: NativeAiRig ->
                        rig.wake()
                        rig.session.onDoubleTap()
                    },
                    "stop" to { rig: NativeAiRig ->
                        rig.wake()
                        rig.session.stop()
                    },
                    "no speech for 15 s" to { rig: NativeAiRig ->
                        rig.wake()
                        rig.advance(15_000)
                    },
                    "double tap in the hold" to { rig: NativeAiRig ->
                        rig.wake()
                        rig.askAndWait(800)
                        rig.session.onDoubleTap()
                    },
                )
            ends.forEach { (name, end) ->
                val rig = NativeAiRig(this)
                rig.throwOn = { it.endsWith(EXIT_TAIL) }
                end(rig)
                assertTrue(rig.traces.any { it.startsWith("nativeai: end") }, "$name: ${rig.traces}")
                assertTrue(rig.frames.none { it.hex.endsWith(EXIT_TAIL) }, "$name: an EXIT that threw was recorded")
                assertEndedQuietly(rig)
                assertUsableAgain(rig)
                rig.close()
            }
        }

    @Test
    fun `an Error from the closing EXIT is not swallowed but the mic is already free and the session idle`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.wake()
            rig.failure = { AssertionError(PORT_MESSAGE) }
            rig.throwOn = { it.endsWith(EXIT_TAIL) }
            assertThrows<AssertionError> { rig.session.onDoubleTap() }
            rig.advance(0)
            assertNull(rig.mic.holder, "the mic lease is still held")
            assertFalse(rig.session.busy)
            assertEquals(NativeAiPhase.IDLE, rig.session.phase.value)
            assertEquals(0, rig.jobsLeft, "a job of the ended session is left")
            assertUsableAgain(rig)
            rig.close()
        }

    @Test
    fun `a glasses port that throws on every frame leaves nothing held in any phase`() =
        runTest {
            val rig = NativeAiRig(this)
            rig.agentDelayMs = 60_000
            rig.wake()
            rig.askAndWait(800) // THINKING
            assertEquals(NativeAiPhase.THINKING, rig.session.phase.value)
            rig.throwOn = { true }
            rig.advance(2_000) // the heartbeat throws
            assertEndedQuietly(rig)
            rig.session.onEvent(NativeAiEvent.Exit)
            rig.session.stop()
            assertEndedQuietly(rig)
            rig.close()
        }

    @Test
    fun `a cancellation thrown by the glasses port is not taken for a lost link`() {
        var gone = 0
        val glasses = NativeAiGlasses { throw CancellationException("cancelled") }
        val outbox = NativeAiOutbox(glasses, { 0L }, { true }, { gone++ })
        assertThrows<CancellationException> { outbox.send { byteArrayOf(1) } }
        assertThrows<CancellationException> { outbox.exit() }
        assertEquals(0, gone)
    }

    private companion object {
        const val REPLY_HEAD = "0805"
        const val HEARTBEAT_HEAD = "0809"
        const val ENTER_TAIL = "1a020802"
        const val EXIT_TAIL = "1a020803"
    }
}
