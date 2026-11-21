// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiFrames
import app.hudcompanion.glasses.gate.NativeAiPrompt
import app.hudcompanion.hermeslink.link.session.LinkSend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The glasses' "Hey Even" question is listed in the phone's chat log when its `msg.in`
 * leaves (origin voice, the lane of the voice setting), so the question and its answer show together. The rig is the
 * real [VoiceAgent] over the real [ChatLog] (in-memory key), a fake server and the collector's two steps for an answer
 * ([ChatLog.replied] and [VoiceAgent.offer]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceChatRecordTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }
    private val traces = mutableListOf<String>()
    private val sentWords = mutableListOf<String>()
    private var online = true

    private val server =
        object : VoiceServer {
            override suspend fun key(renewal: Boolean): SpeechKey? = null

            override fun sendSpoken(
                text: String,
                sessionId: String,
                audioMs: Long,
            ): String? = if (online) "MSGIN1".also { sentWords += text } else null
        }

    private fun agentWith(chat: ChatLog?) = agentOf { chat }

    private fun agentOf(chat: () -> ChatLog?) = VoiceAgent({ server }, { "S1" to 0L }, { traces += it }, chat)

    /** What the conversation's one collector does with a spoken turn's answer part. */
    private fun answered(
        agent: VoiceAgent,
        lane: String,
        text: String,
    ) {
        val reply = part(lane, text, corr = "MSGIN1")
        rig.log.replied(reply)
        agent.offer(reply, listening = true)
    }

    /** The rule: the spoken question is listed first (his, voice), the answer under it in the same lane. */
    private fun questionThenAnswer(
        messages: List<ChatMessage>,
        question: String,
        answer: String,
    ): Boolean =
        messages.size == 2 &&
            messages[0].mine && messages[0].origin == ChatOrigin.VOICE && messages[0].text == question &&
            !messages[1].mine && messages[1].text == answer && messages[0].lane == messages[1].lane

    private suspend fun TestScope.turn(
        agent: VoiceAgent,
        question: String,
        lane: String,
        reply: String,
    ) {
        val answer = async { agent.answer(question) }
        runCurrent()
        answered(agent, lane, reply)
        runCurrent()
        assertEquals(reply, answer.await())
    }

    @Test
    fun `one spoken turn lists his question with origin voice, then the answer, in the same lane`() =
        runTest {
            turn(agentWith(rig.log), "what is the weather", "assistant", "sunny")
            val listed = rig.messages
            assertTrue(questionThenAnswer(listed, "what is the weather", "sunny"), "$listed")
            assertEquals("MSGIN1", listed[0].id)
            assertEquals("MSGIN1", listed[1].corr)
            assertEquals(ChatState.SENT, listed[0].state)
            assertEquals("assistant", listed[0].lane, "filed under its answer's lane (the home agent)")
            assertEquals(2, rig.restarted().messages.size, "kept sealed like a typed one")
        }

    @Test
    fun `the lane the voice setting names gets the question and the answer`() =
        runTest {
            rig.log.update(ChatSettings(voiceTo = Addressee.LAST_PICKED))
            rig.log.showing(ChatFilter.Agent("work"))
            turn(agentWith(rig.log), "ask work", "work", "done")
            assertEquals(listOf("work", "work"), rig.messages.map { it.lane })
            assertTrue(questionThenAnswer(rig.messages, "ask work", "done"))
        }

    @Test
    fun `the words listed are the words that went out as the msg_in`() =
        runTest {
            turn(agentWith(rig.log), "set a timer for ten minutes", "work", "ok")
            assertEquals(sentWords, rig.messages.filter { it.mine }.map { it.text })
            assertEquals(listOf("set a timer for ten minutes"), sentWords)
        }

    @Test
    fun `a send that did not go out lists nothing, as a typed one does, and the turn still fails the same way`() =
        runTest {
            online = false
            val failure = runCatching { agentWith(rig.log).answer("lost words") }.exceptionOrNull()
            assertEquals(NativeAiFailure.NETWORK, (failure as NativeAiException).failure)
            assertEquals(emptyList<ChatMessage>(), rig.messages)
            val typed = rig.log.asked("typed", null, ChatOrigin.TYPED, LinkSend.NotConnected)
            assertNull(typed, "the typed path lists none")
            assertTrue(traces.none { it.startsWith("chat: recorded") })
        }

    @Test
    fun `the log line carries origin and id, never the words`() =
        runTest {
            turn(agentWith(rig.log), "geheime Worte", "work", "ok")
            assertEquals(listOf("chat: recorded origin=voice id=MSGIN1"), traces.filter { it.startsWith("chat:") })
            assertFalse(traces.any { it.contains("geheime") })
        }

    @Test
    fun `no chat log, no call - a turn without one still runs and records nothing`() =
        runTest {
            turn(agentWith(null), "no log", "work", "fine")
            assertTrue(rig.messages.none { it.mine })
        }

    /** What the real chat lookup did on the main thread of APK 6025: it threw; its message must stay out of the log. */
    private fun mainThreadLookup(): ChatLog? = error(LOOKUP_MESSAGE)

    @Test
    fun `a chat log that throws never fails the spoken turn, the glasses get the REPLY and no prompt`() =
        runTest {
            val rig = NativeAiRig(this)
            val voice = agentOf(::mainThreadLookup)
            rig.agent = { voice.answer(it) }
            rig.wake()
            rig.say("what is the weather")
            rig.endUtterance()
            rig.advance(3_000) // the ask is out, the turn waits for the server's answer
            assertEquals(SpokenRoute.TURN, voice.offer(part("assistant", "sunny", corr = "MSGIN1"), listening = true))
            rig.advance(10_000)
            val sent = rig.frames.map { bare(it.hex) }
            val reply = bare(hex(NativeAiFrames.replyChunk(0, NativeAiFrames.replyChunks("sunny").single())))
            val prompt8 = bare(hex(NativeAiFrames.prompt(0, NativeAiPrompt.AI_SERVER_ERR)))
            assertTrue(reply in sent, "the REPLY never reached the glasses: ${rig.traces}")
            assertFalse(prompt8 in sent, "the glasses got the AI server error screen: ${rig.traces}")
            assertTrue(rig.traces.none { it.contains("error prompt=") }, rig.traces.toString())
            assertEquals(
                listOf("chat: record_failed type=IllegalStateException"),
                traces.filter { it.startsWith("chat:") },
            )
            assertFalse(traces.any { it.contains(LOOKUP_MESSAGE) }, "the exception's message is in a trace")
            rig.session.onDoubleTap()
            rig.close()
        }

    @Test
    fun `the open turn is set before the chat record, so its answer is TURN also when the record fails`() =
        runTest {
            val voice = agentOf(::mainThreadLookup)
            val answer = async { voice.answer("question") }
            runCurrent()
            assertTrue(traces.any { it.startsWith("voice: asked bytes=8 id=MSGIN1") }, traces.toString())
            assertEquals(SpokenRoute.TURN, voice.offer(part("work", "fine", corr = "MSGIN1"), listening = true))
            runCurrent()
            assertEquals("fine", answer.await())
            assertEquals(
                SpokenRoute.LATE,
                voice.offer(part("work", "again", corr = "MSGIN1"), listening = false),
                "asked is kept after the turn",
            )
        }

    @Test
    fun `a cancelled record is not swallowed`() =
        runTest {
            val voice = agentOf { throw CancellationException("turn ended") }
            val failure = runCatching { voice.answer("question") }.exceptionOrNull()
            assertTrue(failure is CancellationException, "$failure")
        }

    @Test
    fun `planted negative - an agent that never calls the chat log fails the question-then-answer rule`() =
        runTest {
            val without = agentWith(null) // what removing the call does: the log is never told
            turn(without, "what is the weather", "assistant", "sunny")
            assertFalse(
                questionThenAnswer(rig.messages, "what is the weather", "sunny"),
                "answer alone: ${rig.messages}",
            )
            assertEquals(1, rig.messages.size)
            assertFalse(rig.messages.single().mine)
        }
}

private const val LOOKUP_MESSAGE = "the chat store opens off the main thread"
