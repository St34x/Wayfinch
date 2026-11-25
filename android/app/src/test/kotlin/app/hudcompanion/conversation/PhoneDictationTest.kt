// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** Phone-mic dictation into the chat field: start, live text, stops, the voice lease and the permission ask. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneDictationTest {
    private fun TestScope.rig() = DictationRig(backgroundScope) { currentTime }

    private fun TestScope.listening(rig: DictationRig) {
        rig.dictation.tap()
        runCurrent()
        advanceTimeBy(STEP_MS)
    }

    @Test
    fun `a tap with the permission starts the recorder and one speech stream and takes the voice`() =
        runTest {
            val rig = rig()
            listening(rig)
            assertTrue(rig.dictation.listening)
            assertEquals(1, rig.recorder.started)
            assertEquals(1, rig.speech.calls)
            assertEquals(1, rig.speech.open)
            assertEquals(MicOwner.PHONE_DICTATION, rig.mic.holder)
            assertTrue(rig.speech.pcm > 0, "the recorder's PCM goes to the speech stream")
            assertEquals("dictation: start", rig.lines.single { it.startsWith("dictation:") })
        }

    @Test
    fun `words land live at the end of earlier text and each recognition replaces only the dictation's span`() =
        runTest {
            val rig = rig()
            rig.field.value = "Hello"
            listening(rig)
            rig.speech.say("how are")
            runCurrent()
            assertEquals("Hello how are", rig.field.value)
            rig.speech.say("how are you")
            runCurrent()
            assertEquals("Hello how are you", rig.field.value)
            assertTrue(rig.dictation.listening, "our own writes are not his edit")
        }

    @Test
    fun `words go in at the cursor of the tap and the text after it never changes`() =
        runTest {
            val rig = rig()
            rig.field.value = "ab cd"
            rig.field.cursor = 2
            listening(rig)
            rig.speech.say("x")
            runCurrent()
            rig.speech.say("x y")
            runCurrent()
            assertEquals("ab x y cd", rig.field.value)
        }

    @Test
    fun `a second tap releases the recorder at once ends the stream frees the voice and keeps the text`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("keep this")
            runCurrent()
            rig.dictation.tap()
            assertEquals(1, rig.recorder.released, "released in the tap itself")
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals(0, rig.speech.open)
            assertNull(rig.mic.holder)
            assertEquals("keep this", rig.field.value)
            assertTrue(rig.lines.contains("dictation: stop reason=tap updates=1"))
        }

    @Test
    fun `a pause or an end of utterance does not stop listening`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("one")
            rig.speech.pause()
            runCurrent()
            advanceTimeBy(PAUSE_MS)
            assertTrue(rig.dictation.listening)
            assertEquals(0, rig.recorder.released)
        }

    @Test
    fun `by default a minute without a word keeps listening`() =
        runTest {
            val rig = rig()
            listening(rig)
            advanceTimeBy(MINUTE_MS)
            runCurrent()
            assertTrue(rig.dictation.listening)
        }

    @Test
    fun `with the silence setting at 15 s it stops 15 s after the last word and the text stays`() =
        runTest {
            val rig = rig()
            rig.silenceMs = SILENCE_MS
            listening(rig)
            rig.speech.say("still here")
            runCurrent()
            advanceTimeBy(SILENCE_MS - STEP_MS)
            assertTrue(rig.dictation.listening, "a word restarted the wait")
            advanceTimeBy(SILENCE_MS)
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals("still here", rig.field.value)
            assertTrue(rig.lines.any { it.startsWith("dictation: stop reason=silence") })
        }

    @Test
    fun `send while listening stops first so the shown text goes and a later word never lands`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("send me")
            runCurrent()
            rig.dictation.stopForSend()
            val shown = rig.field.value
            rig.field.value = "" // the composer empties the field after the send
            rig.speech.say("send me later")
            runCurrent()
            assertEquals("send me", shown)
            assertEquals("", rig.field.value)
            assertEquals(0, rig.speech.open)
            assertEquals(1, rig.recorder.released)
        }

    @Test
    fun `his own edit while it listens is kept and stops the dictation`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("hello")
            runCurrent()
            rig.field.type("!")
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals("hello!", rig.field.value)
            rig.speech.say("hello world")
            runCurrent()
            assertEquals("hello!", rig.field.value)
            assertTrue(rig.lines.any { it.startsWith("dictation: stop reason=edit") })
        }

    @Test
    fun `a glasses turn holding the voice blocks the mic until it ends`() =
        runTest {
            val rig = rig()
            assertTrue(rig.mic.acquire(MicOwner.NATIVE_AI))
            listening(rig)
            assertFalse(rig.dictation.listening)
            assertEquals(0, rig.recorder.started)
            assertEquals(0, rig.speech.calls, "no stream, so no voice.session")
            assertEquals(DictationNotice.BUSY, rig.dictation.notice)
            assertEquals(MicOwner.NATIVE_AI, rig.mic.holder, "the glasses turn keeps the voice")
            rig.mic.release(MicOwner.NATIVE_AI)
            listening(rig)
            assertTrue(rig.dictation.listening)
            assertEquals(DictationNotice.NONE, rig.dictation.notice)
        }

    @Test
    fun `a glasses wake during a dictation is refused and the dictation goes on with one stream`() =
        runTest {
            val rig = rig()
            listening(rig)
            assertFalse(rig.mic.acquire(MicOwner.NATIVE_AI), "the wake cannot take the voice")
            advanceTimeBy(STEP_MS)
            assertTrue(rig.dictation.listening)
            assertEquals(MicOwner.PHONE_DICTATION, rig.mic.holder)
            assertEquals(1, rig.speech.maxOpen, "never two speech streams at once")
        }

    @Test
    fun `with no welcomed link or a read-only lane a tap starts nothing and asks nothing`() =
        runTest {
            val rig = rig()
            rig.ready = false
            rig.ask.grant = false
            listening(rig)
            assertFalse(rig.dictation.listening)
            assertEquals(0, rig.recorder.started)
            assertEquals(0, rig.speech.calls)
            assertTrue(rig.ask.requests.isEmpty() && rig.ask.opened.isEmpty())
        }

    @Test
    fun `the first tap without the permission shows Android's dialog once and Allow starts with no second tap`() =
        runTest {
            val rig = rig()
            rig.ask.grant = false
            listening(rig)
            assertEquals(1, rig.ask.requests.size)
            assertEquals(0, rig.recorder.started)
            rig.ask.grant = true
            rig.dictation.permission(true)
            runCurrent()
            assertTrue(rig.dictation.listening)
            assertEquals(1, rig.recorder.started)
        }

    @Test
    fun `Deny starts nothing and leaves the mic idle`() =
        runTest {
            val rig = rig()
            rig.ask.grant = false
            listening(rig)
            rig.dictation.permission(false)
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals(0, rig.recorder.started)
            assertNull(rig.mic.holder)
        }

    @Test
    fun `after don't ask again five taps never ask and each opens this app's settings page once`() =
        runTest {
            val rig = rig()
            rig.ask.grant = false
            rig.ask.asked = true
            rig.ask.showAgain = false
            repeat(TAPS) { listening(rig) }
            assertTrue(rig.ask.requests.isEmpty(), "the system dialog is never requested again")
            assertEquals(List(TAPS) { "package:app.example.dictation" }, rig.ask.opened)
            assertEquals(DictationNotice.DENIED, rig.dictation.notice)
            assertEquals(0, rig.recorder.started)
            rig.ask.grant = true
            listening(rig)
            assertTrue(rig.dictation.listening, "allowed in the settings: the next tap starts")
        }

    @Test
    fun `after Only this time expired the next tap asks Android again`() =
        runTest {
            val rig = rig()
            rig.ask.asked = true
            listening(rig)
            rig.dictation.tap()
            runCurrent()
            rig.ask.grant = false
            rig.ask.showAgain = false
            listening(rig)
            assertEquals(1, rig.ask.requests.size, "the dialog, not the settings page")
            assertTrue(rig.ask.opened.isEmpty())
        }

    @Test
    fun `a refused key or a failed stream stops it releases the recorder keeps the words and asks nothing more`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("so far")
            runCurrent()
            rig.speech.fail()
            runCurrent()
            assertFalse(rig.dictation.listening)
            assertEquals(1, rig.recorder.released)
            assertEquals("so far", rig.field.value)
            assertEquals(DictationNotice.UNAVAILABLE, rig.dictation.notice)
            assertNull(rig.mic.holder)
            advanceTimeBy(MINUTE_MS)
            assertEquals(1, rig.speech.calls, "no new stream or key until his next tap")
        }

    @Test
    fun `a failure before any word leaves the field unchanged`() =
        runTest {
            val rig = rig()
            rig.field.value = "typed"
            listening(rig)
            rig.speech.fail()
            runCurrent()
            assertEquals("typed", rig.field.value)
            assertEquals(DictationNotice.UNAVAILABLE, rig.dictation.notice)
        }

    @Test
    fun `link loss background and revocation each release the recorder in that call and keep the text`() =
        runTest {
            val stops =
                listOf<(PhoneDictation) -> Unit>(
                    { it.linkLost() },
                    { it.background() },
                    { it.revoked() },
                )
            val reasons = listOf("link", "background", "revoked")
            stops.zip(reasons).forEach { (stop, reason) ->
                val rig = rig()
                listening(rig)
                rig.speech.say("words")
                runCurrent()
                stop(rig.dictation)
                assertEquals(1, rig.recorder.released, "$reason: released in the callback")
                assertFalse(rig.dictation.listening)
                runCurrent()
                advanceTimeBy(MINUTE_MS)
                assertEquals(0, rig.speech.open, "$reason: the stream is cancelled")
                assertEquals(1, rig.recorder.started, "$reason: coming back does not restart it")
                assertEquals("words", rig.field.value)
                assertNull(rig.mic.holder)
                assertTrue(rig.lines.contains("dictation: stop reason=$reason updates=1"))
            }
        }

    @Test
    fun `a late grant or any event without his tap starts nothing`() =
        runTest {
            val rig = rig()
            rig.dictation.permission(true)
            rig.dictation.edited()
            rig.dictation.background()
            rig.dictation.linkLost()
            runCurrent()
            assertEquals(0, rig.recorder.started)
            assertEquals(0, rig.speech.calls)
        }

    @Test
    fun `a tap and a second tap with no speech leave the field unchanged`() =
        runTest {
            val rig = rig()
            rig.field.value = "draft"
            listening(rig)
            rig.dictation.tap()
            runCurrent()
            assertEquals("draft", rig.field.value)
            assertFalse(rig.dictation.listening)
        }

    @Test
    fun `no spoken word reaches a log line and every dictation line is counts and reasons only`() =
        runTest {
            val rig = rig()
            listening(rig)
            val canary = "zebra-canary-7"
            rig.speech.say(canary)
            runCurrent()
            rig.speech.fail()
            runCurrent()
            assertTrue(rig.lines.none { canary in it }, "a word in the log")
            val shape = Regex("dictation: (start|stop reason=[a-z]+ updates=\\d+|failed failure=[a-z]+)")
            rig.lines.filter { it.startsWith("dictation:") }.forEach { assertTrue(shape.matches(it), it) }
        }

    @Test
    fun `whatever stops it nothing is sent and a dictated yes approves nothing`() =
        runTest {
            val rig = rig()
            listening(rig)
            rig.speech.say("yes")
            runCurrent()
            rig.dictation.stopForSend()
            runCurrent()
            assertEquals("yes", rig.field.value, "the text waits in the field for his Send")
            assertTrue(rig.lines.none { "msg" in it || "approv" in it })
        }

    private companion object {
        const val STEP_MS = 50L
        const val PAUSE_MS = 5_000L
        const val MINUTE_MS = 60_000L
        const val SILENCE_MS = 15_000L
        const val TAPS = 5
    }
}
