// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.conversation.DictationNotice
import app.hudcompanion.conversation.DictationPorts
import app.hudcompanion.conversation.FakeDictationField
import app.hudcompanion.conversation.FakeDictationRecorder
import app.hudcompanion.conversation.FakeMicAsk
import app.hudcompanion.conversation.MicLease
import app.hudcompanion.conversation.MicOwner
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.conversation.ScriptedDictationSpeech
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The composer mic's dictation as the link session holds it: it takes the session's one voice lease (the one the
 * glasses turn takes), and the session's own link listener stops the dictation it follows on a link drop and on a
 * revocation. The dictation runs over the shared fakes (recorder, speech, permission, field) on the rig's main thread,
 * as the wiring builds it; the session is the real controller over the fake link. Planted negatives: a dictation over
 * a lease of its own starts while the glasses hold the session's, and a dictation the session does not follow keeps
 * listening after a drop. An activity's destroy unfollows its dictation; an older activity's late destroy leaves the
 * newer one followed.
 */
class ProtoDictationTest {
    private val rig = ProtoRig()
    private val scope = CoroutineScope(SupervisorJob() + rig.main)
    private val lines = CopyOnWriteArrayList<String>()
    private val recorder = FakeDictationRecorder()
    private val speech = ScriptedDictationSpeech()
    private val field = FakeDictationField()

    /** Runs one test body and always stops the dictation scope and the rig after it. */
    private fun running(body: () -> Unit) {
        try {
            body()
        } finally {
            scope.cancel()
            rig.close()
        }
    }

    private fun <T> onMain(block: () -> T): T = runBlocking(rig.main) { block() }

    /** A dictation over [mic] with the test's fakes, as `DictationWiring.build` makes one over the session's env. */
    private fun dictationOver(
        mic: MicLease,
        rec: FakeDictationRecorder = recorder,
        stt: ScriptedDictationSpeech = speech,
    ): PhoneDictation {
        val ports = DictationPorts(rec, stt, FakeMicAsk(), field)
        return PhoneDictation(ports, NativeAiEnv(System::currentTimeMillis, { lines += it }, mic), scope)
    }

    private fun startedLink() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.linkUp()
        rig.settle()
    }

    /** A followed dictation listening with [words] in the field. */
    private fun listening(words: String): PhoneDictation {
        val phone = onMain { rig.controller.follow(dictationOver(rig.controller.voiceMic)) }
        onMain { phone.tap() }
        rig.await("the stream is open") { onMain { speech.open } == 1 }
        speech.say(words)
        rig.await("the words are in the field") { onMain { field.value } == words }
        return phone
    }

    @Test
    fun `a glasses turn holding the session's voice leaves the mic tap without a recorder or a stream`() =
        running {
            startedLink()
            val phone = onMain { rig.controller.follow(dictationOver(rig.controller.voiceMic)) }
            onMain {
                assertTrue(rig.controller.voiceMic.acquire(MicOwner.NATIVE_AI), "the glasses turn takes the voice")
                phone.tap()
            }
            rig.settle()
            assertEquals(0, onMain { recorder.started }, "no recorder starts")
            assertEquals(0, onMain { speech.calls }, "no speech stream (no voice.session) leaves")
            assertFalse(onMain { phone.listening })
            assertEquals(DictationNotice.BUSY, onMain { phone.notice }, "the one short line: the glasses hold it")
            assertTrue(lines.any { "reason=busy" in it })

            // planted negative: a dictation over a lease of its own would start beside the glasses turn
            val ownRecorder = FakeDictationRecorder()
            val ownSpeech = ScriptedDictationSpeech()
            val own = onMain { dictationOver(MicLease(), ownRecorder, ownSpeech) }
            onMain { own.tap() }
            rig.await("the second holder records") { onMain { ownSpeech.open } == 1 }
            assertTrue(onMain { own.listening }, "a second lease lets two voices run: the rule would not see it")
            onMain { own.tap() }

            onMain {
                rig.controller.voiceMic.release(MicOwner.NATIVE_AI) // the glasses turn ends
                phone.tap()
            }
            rig.await("the next tap starts a dictation") { onMain { speech.open } == 1 }
            assertTrue(onMain { phone.listening })
            assertEquals(MicOwner.PHONE_DICTATION, onMain { rig.controller.voiceMic.holder })
        }

    @Test
    fun `a link drop stops the followed dictation with its words kept and no audio after it`() =
        running {
            startedLink()
            val phone = listening("hello there")
            rig.link.status.value = LinkStatus() // the link dropped
            rig.await("the dictation stopped") { !onMain { phone.listening } }
            rig.await("the stream closed") { onMain { speech.open } == 0 }
            assertEquals("hello there", onMain { field.value }, "the text stays")
            assertTrue(onMain { recorder.released } >= 1, "the recorder is released")
            assertNull(onMain { rig.controller.voiceMic.holder }, "the voice is free again")
            assertTrue(lines.any { "reason=link" in it }, "stopped for the link: $lines")
            val bytes = recorder.bytes
            rig.settle()
            assertEquals(bytes, recorder.bytes, "no audio is read after the stop")

            // planted negative: a dictation the session does not follow keeps listening after a drop
            rig.linkUp()
            rig.settle()
            val loose = onMain { dictationOver(MicLease()) }
            onMain { loose.tap() }
            rig.await("the loose stream is open") { onMain { speech.open } == 1 }
            rig.link.status.value = LinkStatus()
            rig.settle()
            assertTrue(onMain { loose.listening }, "only the followed dictation hears the drop")
            onMain { loose.tap() }
        }

    @Test
    fun `a dictation unfollowed at its activity's destroy is no longer reached by the session`() =
        running {
            startedLink()
            val phone = onMain { rig.controller.follow(dictationOver(rig.controller.voiceMic)) }
            onMain { rig.controller.unfollow(phone) } // its activity was destroyed
            // only to observe the reference: a destroyed activity's away() has already stopped its dictation
            onMain { phone.tap() }
            rig.await("the stream is open") { onMain { speech.open } == 1 }
            rig.link.status.value = LinkStatus() // the link dropped
            rig.settle()
            assertTrue(onMain { phone.listening }, "the session no longer holds it, so the drop does not reach it")
            assertTrue(lines.none { "reason=link" in it }, "no stop through the session: $lines")
            onMain { phone.tap() }
        }

    @Test
    fun `the destroy of an older activity leaves the newer activity's dictation followed`() =
        running {
            startedLink()
            val older = onMain { dictationOver(rig.controller.voiceMic, FakeDictationRecorder()) }
            onMain { rig.controller.follow(older) }
            val phone = listening("hello there") // the rebuilt activity bound its own dictation
            onMain { rig.controller.unfollow(older) } // the older activity's destroy comes after that
            rig.link.status.value = LinkStatus() // the link dropped
            rig.await("the newer dictation stopped") { !onMain { phone.listening } }
            assertEquals("hello there", onMain { field.value }, "the text stays")
            assertTrue(lines.any { "reason=link" in it }, "stopped for the link: $lines")
        }

    @Test
    fun `a revocation cancels the stream releases the recorder and lists nothing`() =
        running {
            startedLink()
            val phone = listening("secret words")
            rig.link.status.value = LinkStatus(LinkState.REVOKED)
            rig.await("revoked") { rig.controller.revoked }
            rig.await("the dictation stopped") { !onMain { phone.listening } }
            rig.await("the stream is cancelled") { onMain { speech.open } == 0 }
            assertTrue(onMain { recorder.released } >= 1, "the recorder is released")
            assertNull(onMain { rig.controller.voiceMic.holder })
            assertTrue(lines.any { "reason=revoked" in it }, "stopped by the revocation, before the link drop: $lines")
            val listed = rig.controller.ui.value.entries
            assertTrue(listed.isEmpty(), "nothing is listed")
            assertTrue(lines.none { "secret" in it }, "no word in a trace line")
            val bytes = recorder.bytes
            rig.settle()
            assertEquals(bytes, recorder.bytes, "no audio is read after the revocation")
        }
}
