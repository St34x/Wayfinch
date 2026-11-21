// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A link with lanes, as the real facade: a lane outside its `welcome.lanes` is refused before anything leaves. */
internal class LaneLink(
    override val chat: ChatLog?,
) : ConversationLink {
    val status = MutableStateFlow(LinkStatus())
    val welcome = MutableStateFlow(LinkAgents(listOf("assistant", "work")))
    val inbound = Channel<LinkReply>(Channel.UNLIMITED)
    val lanes = Channel<LaneRefusal>(Channel.UNLIMITED)
    val frames = CopyOnWriteArrayList<Pair<String, String?>>()

    override val state: StateFlow<LinkStatus> = status
    override val agents: StateFlow<LinkAgents> = welcome
    override val replies: Flow<LinkReply> = inbound.receiveAsFlow()
    override val messages: Flow<MsgOutBody> = replies.map { it.body }
    override val refusals: Flow<LaneRefusal> = lanes.receiveAsFlow()

    override fun send(text: String): String? = (sendTo(text, null) as? LinkSend.Sent)?.id

    override fun sendTo(
        text: String,
        lane: String?,
    ): LinkSend =
        when {
            !status.value.connected -> {
                LinkSend.NotConnected
            }

            lane != null && lane !in welcome.value.lanes -> {
                LinkSend.LaneNotEnrolled
            }

            else -> {
                frames += text to lane
                LinkSend.Sent(ulid())
            }
        }
}

/** The conversation feeding the chat log: lanes on send, answers and refusals listed, no wipe but a revocation's. */
class ChatConversationTest {
    @TempDir
    lateinit var dir: File

    private val chat by lazy { ChatRig(dir) }
    private val link by lazy { LaneLink(chat.log) }
    private val main = Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    private val store = MemoryConversationStore()
    private val events =
        object : ConversationEvents {
            override fun answered(text: String) = Unit

            override fun revoked() = Unit

            override fun linkChanged(change: LinkChange) = Unit
        }
    private val controller = ConversationController(store, scope, events)

    @AfterEach
    fun close() {
        scope.cancel()
        main.shutdownNow()
    }

    private fun settle() {
        repeat(3) {
            main.submit {}.get(WAIT_S, TimeUnit.SECONDS)
            Thread.sleep(SETTLE_MS)
        }
    }

    private fun up() {
        controller.attach(link)
        link.status.value = LinkStatus(connected = true)
        settle()
    }

    @Test
    fun `a text sent with work picked goes to lane work and in All to the home lane`() {
        up()
        assertTrue(controller.send("to work", true, link, ChatFilter.Agent("work")))
        assertTrue(controller.send("to home", true, link))
        assertEquals(listOf("to work" to "work", "to home" to null), link.frames.toList())
        assertEquals(listOf("work", null), chat.messages.map { it.lane })
        assertEquals(listOf("assistant", "work"), chat.view.agents.map { it.lane }, "welcome lanes reached the chat")
    }

    @Test
    fun `a lane the phone is not enrolled for sends no frame and is listed as not sent`() {
        up()
        assertFalse(controller.send("to gamma", true, link, ChatFilter.Agent("gamma")))
        assertEquals(emptyList<Pair<String, String?>>(), link.frames.toList())
        assertEquals(NotSentReason.LANE_NOT_ENROLLED, chat.messages.single().notSent)
    }

    @Test
    fun `typing yes is one msg_in and nothing else`() {
        up()
        assertTrue(controller.send("yes", true, link))
        assertEquals(listOf("yes" to null), link.frames.toList())
        assertEquals(listOf("yes"), chat.messages.map { it.text })
    }

    @Test
    fun `with no link nothing is sent and the stored chat stays readable`() {
        chat.log.replied(part("work", "kept"))
        controller.attach(link)
        settle()
        assertFalse(controller.send("offline", false, link))
        assertEquals(listOf("kept"), chat.messages.map { it.text })
    }

    @Test
    fun `answers, parts and refusals from the link reach the chat`() {
        up()
        controller.send("q", true, link, ChatFilter.Agent("work"))
        val id = chat.messages.single().id
        link.inbound.trySend(part("work", "half ", corr = id, final = false))
        link.inbound.trySend(part("work", "whole", corr = id))
        link.lanes.trySend(LaneRefusal(id, "lane_forbidden"))
        settle()
        assertEquals(listOf("q", "half whole"), chat.messages.map { it.text })
        assertEquals(NotSentReason.LANE_FORBIDDEN, chat.messages.first().notSent)
    }

    @Test
    fun `connection loss, refusals, re-enrol, update and access denied wipe nothing, and a restart keeps all`() {
        up()
        controller.send("q", true, link, ChatFilter.Agent("work"))
        link.inbound.trySend(part("work", "a"))
        settle()
        val states =
            listOf(
                LinkStatus(LinkState.NO_CONNECTION),
                LinkStatus(LinkState.ACCESS_DENIED, deniedInRow = 3),
                LinkStatus(LinkState.REENROL),
                LinkStatus(LinkState.UPDATE_APP),
                LinkStatus(connected = true),
            )
        states.forEach {
            link.status.value = it
            settle()
        }
        assertEquals(listOf("q", "a"), chat.messages.map { it.text })
        assertEquals(listOf("q", "a"), chat.restarted().messages.map { it.text }, "a kill or an update keeps them")
    }

    @Test
    fun `after Revoked no later answer is listed`() {
        up()
        link.inbound.trySend(part("work", "before"))
        settle()
        link.status.value = LinkStatus(LinkState.REVOKED)
        settle()
        chat.log.wipe() // the revocation's step-5 hook, in the same run as the state
        link.inbound.trySend(part("work", "after"))
        settle()
        assertEquals(emptyList<ChatMessage>(), chat.messages)
        assertEquals(emptyList<File>(), chat.files())
    }

    private companion object {
        const val WAIT_S = 5L
        const val SETTLE_MS = 30L
    }
}
