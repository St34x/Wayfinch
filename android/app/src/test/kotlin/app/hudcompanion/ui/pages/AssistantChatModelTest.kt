// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.conversation.ChatAgent
import app.hudcompanion.conversation.ChatAuthor
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatMessage
import app.hudcompanion.conversation.ChatOrigin
import app.hudcompanion.conversation.ChatState
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.NotSentReason
import app.hudcompanion.hermeslink.link.LinkStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Assistant chat with the agent chip as a pure model: store view -> list, chip, addressee, offline. */
class AssistantChatModelTest {
    private val up = ConversationState(link = LinkStatus(connected = true))
    private val assistant = ChatAgent("assistant", "assistant", writable = true, unread = 0)
    private val work = ChatAgent("work", "work", writable = true, unread = 0)

    /** His question; [refused] set = not sent for that reason. */
    private fun question(
        id: String,
        lane: String?,
        text: String,
        refused: NotSentReason? = null,
    ) = ChatMessage(
        id,
        TIME,
        true,
        lane,
        null,
        ChatOrigin.TYPED,
        text,
        null,
        if (refused == null) ChatState.SENT else ChatState.NOT_SENT,
        refused,
    )

    private fun answer(
        id: String,
        lane: String,
        text: String,
        corr: String,
    ) = ChatMessage(id, TIME + 1, false, lane, lane, ChatOrigin.TYPED, text, corr, ChatState.COMPLETE)

    private fun facts(
        view: ChatView,
        conversation: ConversationState = up,
    ) = AssistantFacts(view, conversation, available = true)

    @Test
    fun `an empty store with one agent shows the empty state, no chip, and the hint names that agent`() {
        val ui = assistantChatUi(facts(ChatView(agents = listOf(assistant), homeLane = "assistant")), null)
        assertTrue(ui.empty)
        assertFalse(ui.chip)
        assertEquals("assistant", ui.agent?.name)
        assertEquals(ChatFilter.All, ui.filter)
    }

    @Test
    fun `his question is labelled You and the answer with its agent, the last question carries Sent`() {
        val view =
            ChatView(
                messages = listOf(question("q1", "assistant", "hi"), answer("a1", "assistant", "hello", "q1")),
                agents = listOf(assistant),
                homeLane = "assistant",
            )
        val items = assistantChatUi(facts(view), null).items
        val asked = items[0] as AssistantItem.Question
        val answered = items[1] as AssistantItem.Answer
        assertEquals(ChatAuthor.You("assistant"), asked.label?.author)
        assertEquals(AssistantMarker.Sent, asked.marker)
        assertEquals(ChatAuthor.Agent("assistant"), answered.label?.author)
        assertEquals(TIME + 1, answered.label?.time)
        assertEquals("hello", answered.text)
    }

    @Test
    fun `a spoken turn in the store is listed like a typed one`() {
        val spoken = question("v1", "assistant", "weather?").copy(origin = ChatOrigin.VOICE)
        val view = ChatView(messages = listOf(spoken), agents = listOf(assistant), homeLane = "assistant")
        val asked = assistantChatUi(facts(view), null).items.single() as AssistantItem.Question
        assertEquals("weather?", asked.text)
    }

    @Test
    fun `with two agents the chip shows them home first, no All, and the picked one filters the list`() {
        val view =
            ChatView(
                messages =
                    listOf(
                        question("q1", "assistant", "a"),
                        answer("a1", "assistant", "b", "q1"),
                        question("q2", "work", "c"),
                        answer("a2", "work", "d", "q2"),
                    ),
                agents = listOf(assistant, work),
                homeLane = "assistant",
            )
        val home = assistantChatUi(facts(view), null)
        assertTrue(home.chip)
        assertEquals(listOf("assistant", "work"), home.agents.map { it.name })
        assertEquals(0, home.picked)
        assertEquals(ChatFilter.Agent("assistant"), home.filter)
        val picked = assistantChatUi(facts(view), "work")
        assertEquals(1, picked.picked)
        assertEquals(listOf("c", "d"), picked.items.map(::textOf))
        assertEquals(ChatFilter.Agent("work"), picked.filter)
    }

    @Test
    fun `a typed text goes to the picked agent's lane with a chip and to the home lane without one`() {
        val two = ChatView(agents = listOf(assistant, work), homeLane = "assistant")
        assertEquals(ChatFilter.Agent("work"), assistantChatUi(facts(two), "work").filter)
        val one = ChatView(agents = listOf(assistant), homeLane = "assistant")
        assertEquals(ChatFilter.All, assistantChatUi(facts(one), "assistant").filter) // All: the home lane (null)
        val gone = assistantChatUi(facts(two), "gamma")
        assertEquals(ChatFilter.Agent("assistant"), gone.filter) // a lane that left: back to the first agent
    }

    @Test
    fun `an agent seen only in the store is read-only and Send is off`() {
        val old = ChatAgent("beta", "beta", writable = false, unread = 0)
        val ui = assistantChatUi(facts(ChatView(agents = listOf(assistant, old), homeLane = "assistant")), "beta")
        assertFalse(ui.writable)
        assertFalse(ui.canSend(facts(ChatView()), "hello"))
        assertTrue(assistantChatUi(facts(ChatView(agents = listOf(assistant))), null).canSend(facts(ChatView()), "hi"))
    }

    @Test
    fun `another agent's unread answers set the dot, the picked agent's do not`() {
        val waiting = work.copy(unread = 2)
        val view = ChatView(agents = listOf(assistant, waiting), homeLane = "assistant")
        assertTrue(assistantChatUi(facts(view), "assistant").otherUnread)
        assertFalse(assistantChatUi(facts(view), "work").otherUnread)
        assertEquals(2, assistantChatUi(facts(view), "assistant").agents[1].unread)
    }

    @Test
    fun `offline the list stays readable and Send is off`() {
        val view =
            ChatView(
                messages = listOf(question("q1", "assistant", "hi")),
                agents = listOf(assistant),
                homeLane = "assistant",
            )
        val offline = facts(view, ConversationState())
        val ui = assistantChatUi(offline, null)
        assertTrue(ui.offline)
        assertEquals(1, ui.items.size)
        assertFalse(ui.canSend(offline, "again"))
        assertFalse(assistantChatUi(facts(view), null).offline)
        assertFalse(assistantChatUi(facts(view), null).canSend(facts(view), "   "))
    }

    @Test
    fun `a question the server would not route says no agent takes this, never the code, and keeps Retry`() {
        val refused = question("q1", "work", "hi", NotSentReason.LANE_UNROUTED)
        val later = question("q2", "work", "again")
        val view = ChatView(messages = listOf(refused, later), agents = listOf(work), homeLane = "work")
        val items = assistantChatUi(facts(view), null).items.map { it as AssistantItem.Question }
        assertEquals(AssistantMarker.NotSent(RefusalWords.UNROUTED), items[0].marker)
        assertEquals(R.string.app_assistant_refused_unrouted, refusalWordRes(RefusalWords.UNROUTED))
        assertEquals(AssistantMarker.Sent, items[1].marker)
        assertEquals(RefusalWords.FORBIDDEN, notSentWords(NotSentReason.LANE_NOT_ENROLLED))
        assertEquals(RefusalWords.OTHER, notSentWords(null))
    }

    @Test
    fun `no agent known yet, no chip, no picked agent, the list shows everything`() {
        val ui = assistantChatUi(facts(ChatView()), null)
        assertNull(ui.agent)
        assertFalse(ui.chip)
        assertTrue(ui.writable)
        assertEquals(ChatFilter.All, ui.filter)
    }

    private fun textOf(item: AssistantItem): String =
        when (item) {
            is AssistantItem.Question -> item.text
            is AssistantItem.Answer -> item.text
        }

    private companion object {
        const val TIME = 1_763_300_000_000L
    }
}
