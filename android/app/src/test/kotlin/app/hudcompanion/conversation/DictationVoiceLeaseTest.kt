// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val STEP_MS = 50L

/**
 * One voice lease between a real glasses turn (the rig's NativeAiSession, woken by the glasses' WAKE_UP) and the phone
 * dictation over that same lease: whoever started first keeps the voice, both ways, and never two speech streams run
 * at once. The dictation's notice follows the glasses' hold, so the composer mic dims while they hold the voice and
 * comes back when they give it back. Fakes: DICT-2's recorder, speech, permission and field.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DictationVoiceLeaseTest {
    private val recorder = FakeDictationRecorder()
    private val speech = ScriptedDictationSpeech()
    private val lines = mutableListOf<String>()

    /** A dictation over the glasses session's own lease, on the rig's scope and virtual time. */
    private fun phoneOver(rig: NativeAiRig): PhoneDictation {
        val ports = DictationPorts(recorder, speech, FakeMicAsk(), FakeDictationField())
        return PhoneDictation(ports, NativeAiEnv({ rig.now }, { lines += it }, rig.mic), rig.scope)
    }

    @Test
    fun `a running glasses turn dims the mic, his tap starts no recorder and no stream, the mic returns after it`() =
        runTest {
            val rig = NativeAiRig(this)
            val phone = phoneOver(rig)
            var redraws = 0
            phone.onChange = { redraws++ }
            rig.wake()
            assertTrue(rig.session.busy, "the glasses turn runs")
            assertEquals(MicOwner.NATIVE_AI, rig.mic.holder)
            assertEquals(DictationNotice.HELD, phone.notice, "dim and no line before any tap")
            assertEquals(1, redraws, "the glasses taking the voice redraws the mic")

            phone.tap()
            rig.advance(STEP_MS)
            assertFalse(phone.listening)
            assertEquals(0, recorder.started, "no recorder starts")
            assertEquals(0, speech.calls, "no phone speech stream, so no voice.session")
            assertEquals(DictationNotice.BUSY, phone.notice, "his tap gets the one short line")
            assertTrue(rig.audioMax <= 1, "only the glasses' own stream")
            assertTrue(lines.any { "reason=busy" in it })

            rig.session.onDoubleTap() // the turn ends
            assertNull(rig.mic.holder)
            assertEquals(DictationNotice.NONE, phone.notice, "the dim mic and its line end with the turn")
            phone.tap()
            rig.advance(STEP_MS)
            assertTrue(phone.listening, "the next tap starts a dictation")
            assertEquals(1, speech.open)
            phone.tap()
            rig.close()
        }

    @Test
    fun `a glasses wake during a dictation is refused, the window is not served and one speech stream runs`() =
        runTest {
            val rig = NativeAiRig(this)
            val phone = phoneOver(rig)
            phone.tap()
            rig.advance(STEP_MS)
            assertTrue(phone.listening)
            speech.say("tell dev")
            rig.advance(STEP_MS)

            rig.wake()
            rig.advance(STEP_MS)
            assertTrue(rig.traces.any { it == "nativeai: wake refused, mic is held" }, rig.traces.toString())
            assertFalse(rig.session.busy, "the glasses turn does not start")
            assertTrue(rig.frames.isEmpty(), "no ENTER: the glasses window is not served")
            assertEquals(0, rig.audioMax, "the glasses mic is never armed")
            assertTrue(phone.listening, "the dictation goes on")
            assertEquals(MicOwner.PHONE_DICTATION, rig.mic.holder)
            assertEquals(DictationNotice.NONE, phone.notice, "the phone's own hold never dims its mic")
            assertEquals(1, speech.maxOpen, "never two speech streams at once")

            // planted negative: the same wake with the voice free starts the turn, so the refusal above is the lease
            phone.tap()
            assertNull(rig.mic.holder)
            rig.wake()
            assertTrue(rig.session.busy, "with the voice free the wake starts the glasses turn")
            rig.close()
        }
}
