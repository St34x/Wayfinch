// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conversation.ChatEntry
import app.hudcompanion.conversation.ChatOrigin
import app.hudcompanion.conversation.MicLease
import app.hudcompanion.conversation.MicOwner
import app.hudcompanion.conversation.NativeAiAudio
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.NativeAiGlasses
import app.hudcompanion.conversation.NativeAiPorts
import app.hudcompanion.conversation.NativeAiSession
import app.hudcompanion.conversation.NativeAiSpeech
import app.hudcompanion.conversation.SpeechKey
import app.hudcompanion.conversation.SpokenRoute
import app.hudcompanion.conversation.SttEvent
import app.hudcompanion.conversation.VoiceAgent
import app.hudcompanion.conversation.VoiceServer
import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A "Hey Even" voice turn on the real main looper, through the process's own chat wiring ([ProtoProcess.voiceChat])
 * and the real [ChatEntry] (Keystore sealer, the app's files): the question is listed once in the chat log (origin
 * voice) and the glasses get the answer, with no error screen (prompt 8). Before the fix the lookup ran `ChatEntry.get`
 * on the main thread, which refuses it, and every voice question ended in the AI server error screen (APK 6025).
 * The glasses, the microphone and the speech provider are fakes; the voice agent (given the process's own chat wiring,
 * the voice chain's `chat` setter takes the same lambda: pinned by PrototypeSourceRulesTest), the native AI session and
 * the chat are the app's own.
 */
class VoiceChatMainThreadInstrumentedTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val traces = CopyOnWriteArrayList<String>()
    private val sentWords = CopyOnWriteArrayList<String>()
    private val lookupOnMain = CopyOnWriteArrayList<Boolean>()
    private val stt = MutableSharedFlow<SttEvent>(extraBufferCapacity = 64)
    private val msgIn = "01EVAI" + System.nanoTime() // a fresh id per run: the chat file outlives the process
    private var session: NativeAiSession? = null

    private val server =
        object : VoiceServer {
            override suspend fun key(renewal: Boolean): SpeechKey? = null

            override fun sendSpoken(
                text: String,
                sessionId: String,
                audioMs: Long,
            ): String = msgIn.also { sentWords += text }
        }

    @After
    fun tearDown() {
        onMain { session?.stop() }
        scope.cancel()
    }

    /** Runs [block] on the main looper and returns its value (the voice turn lives there in the app). */
    private fun <T> onMain(block: () -> T): T {
        var value: Result<T>? = null
        val done = CountDownLatch(1)
        main.post {
            value = runCatching(block)
            done.countDown()
        }
        assertTrue("the main looper did not answer", done.await(WAIT_S, TimeUnit.SECONDS))
        return checkNotNull(value).getOrThrow()
    }

    private fun waitFor(
        what: String,
        until: () -> Boolean,
    ) {
        val end = SystemClock.elapsedRealtime() + WAIT_S * MS
        while (!until() && SystemClock.elapsedRealtime() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out waiting for $what; traces=$traces", until())
    }

    private fun traced(prefix: String) = traces.any { it.startsWith(prefix) }

    private fun speech() =
        NativeAiSpeech { packets ->
            channelFlow {
                launch { packets.collect { } }
                stt.collect { send(it) }
            }
        }

    /** The voice agent over the process's chat wiring; the lookup records which thread it ran on. */
    private fun voiceAgent(env: NativeAiEnv): VoiceAgent {
        val wiring = ProtoProcess.voiceChat()
        return VoiceAgent({ server }, { "S1" to 0L }, env.trace) {
            lookupOnMain += Looper.myLooper() == Looper.getMainLooper()
            wiring()
        }
    }

    @Test
    fun aVoiceTurnOnTheMainLooperWithTheRealChatEntryListsTheQuestionAndShowsNoPrompt8() {
        assertFalse("the test thread is the main thread", Looper.myLooper() == Looper.getMainLooper())
        ChatEntry.get(app) // what the link's start does on a worker before any voice turn
        val env = NativeAiEnv({ SystemClock.elapsedRealtime() }, { traces += it }, MicLease())
        val agent = onMain { voiceAgent(env) }
        val frames = CopyOnWriteArrayList<ByteArray>()
        val audio = NativeAiAudio { flow<ByteArray> { awaitCancellation() } }
        val ports = NativeAiPorts(NativeAiGlasses { frames.add(it) }, audio, speech(), agent)
        onMain { NativeAiSession(ports, env, scope).also { session = it }.onEvent(NativeAiEvent.WakeUp(MAGIC)) }
        waitFor("the window to open") { traced("nativeai: enter") }

        waitFor("the speech stream to listen") { stt.subscriptionCount.value > 0 }
        stt.tryEmit(SttEvent.Words("what is the weather today"))
        stt.tryEmit(SttEvent.EndOfUtterance)
        waitFor("the spoken question to go out") { traced("voice: asked") }

        val reply = LinkReply(msgIn, MsgOutBody(MsgOutKind.ANSWER, "sunny", "glasses:assistant", true))
        val listening = env.mic.holder == MicOwner.NATIVE_AI
        assertTrue("the native AI session holds the mic", listening)
        assertEquals(SpokenRoute.TURN, onMain { agent.offer(reply, listening = listening) })
        waitFor("the answer on the glasses") { traced("nativeai: reply bytes=5") }

        assertEquals("the chat lookup ran on the main looper", listOf(true), lookupOnMain.toList())
        assertTrue("an error screen was shown: $traces", traces.none { it.contains("error prompt=") })
        assertTrue("the chat record failed: $traces", traces.none { it.startsWith("chat: record_failed") })
        assertTrue(
            "the reply was not sent: $traces",
            traces.any { it.startsWith("nativeai: reply") && "sent=true" in it },
        )
        assertTrue("the glasses got no frame", frames.isNotEmpty())
        val log = checkNotNull(ChatEntry.peek()).log
        val messages = log.view.value.messages
        val listed = messages.filter { it.mine && it.id == msgIn }
        assertEquals("the question is listed once: $listed", 1, listed.size)
        assertEquals(ChatOrigin.VOICE, listed.single().origin)
        assertEquals(sentWords.single(), listed.single().text)
        assertTrue("the words that went out hold the question", sentWords.single().contains("weather today"))
    }

    private companion object {
        const val MAGIC = 0x55
        const val WAIT_S = 60L
        const val MS = 1_000L
        const val POLL_MS = 100L
    }
}
