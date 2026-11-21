// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.session.LinkSend
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The per-agent chat model through [ChatLog]: labels, the All and one-agent views, unread counts, refusal markers and
 * the empty state. His own messages come only from the phone's send; every server frame is an agent's message.
 */
class ChatViewsTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }
    private val agents = LinkAgents(listOf("assistant", "work"), mapOf("assistant" to "assistant", "work" to "work"))

    private fun ask(
        text: String,
        lane: String?,
    ): String {
        val id = ulid()
        rig.log.asked(text, lane, ChatOrigin.TYPED, LinkSend.Sent(id))
        return id
    }

    @Test
    fun `an empty store gives an empty chat with no home agent yet`() {
        assertEquals(emptyList<ChatMessage>(), rig.messages)
        assertEquals(emptyList<ChatAgent>(), rig.view.agents)
        assertEquals(null, rig.view.homeLane)
        assertFalse(rig.view.earlierUnreadable)
    }

    @Test
    fun `his question is You to its agent and the answer carries the agent label`() {
        rig.log.welcomed(agents)
        val q = ask("status?", "assistant")
        rig.log.replied(part("assistant", "all green", corr = q, agent = "assistant"))
        val (mine, answer) = rig.messages
        assertEquals(ChatAuthor.You("assistant"), rig.view.author(mine))
        assertEquals(ChatAuthor.Agent("assistant"), rig.view.author(answer))
        assertEquals(NOW, mine.time)
        assertTrue(answer.time > 0)
    }

    @Test
    fun `a question to the home lane is filed under the lane its answer names`() {
        val q = ask("hello", null)
        assertEquals(ChatAuthor.You(null), rig.view.author(rig.messages.single()))
        rig.log.replied(part("assistant", "hi", corr = q))
        assertEquals("assistant", rig.view.homeLane)
        assertEquals("assistant", rig.messages.first().lane)
        assertEquals(ChatAuthor.You("assistant"), rig.view.author(rig.messages.first()))
        assertEquals(listOf("assistant"), rig.view.agents.map { it.lane })
    }

    @Test
    fun `All shows both agents in the order recorded, each with its own label`() {
        rig.log.welcomed(agents)
        rig.log.switched("work", true) // only the home agent is on until its switch is moved
        val a = ask("q front", "assistant")
        rig.log.replied(part("assistant", "a front", corr = a))
        val b = ask("q work", "work")
        rig.log.replied(part("work", "a work", corr = b, agent = "work"))
        val shown = rig.view.shown(ChatFilter.All)
        assertEquals(listOf("q front", "a front", "q work", "a work"), shown.map { it.text })
        val you = ChatAuthor::You
        val agent = ChatAuthor::Agent
        assertEquals(
            listOf(you("assistant"), agent("assistant"), you("work"), agent("work")),
            shown.map(rig.view::author),
        )
    }

    @Test
    fun `picking work shows only work and All keeps counting the others`() {
        rig.log.welcomed(agents)
        rig.log.switched("work", true)
        rig.log.replied(part("assistant", "f1"))
        rig.log.replied(part("work", "d1"))
        rig.log.showing(ChatFilter.Agent("work"))
        assertEquals(listOf("d1"), rig.view.shown(ChatFilter.Agent("work")).map { it.text })
        assertEquals(mapOf("assistant" to 1, "work" to 0), rig.view.agents.associate { it.lane to it.unread })
        assertEquals(1, rig.view.unreadAll)
    }

    @Test
    fun `the chips are the welcome lanes and a lane seen only in the store is read-only`() {
        rig.log.replied(part("gamma", "old answer"))
        rig.log.welcomed(agents)
        val chips = rig.view.agents
        assertEquals(listOf("assistant", "work", "gamma"), chips.map { it.lane })
        assertEquals(listOf(true, true, false), chips.map { it.writable })
    }

    @Test
    fun `an answer for a lane not on screen counts one unread, and picking its chip clears it`() {
        rig.log.welcomed(agents)
        rig.log.switched("work", true)
        rig.log.showing(ChatFilter.Agent("assistant"))
        rig.log.replied(part("work", "first part ", final = false))
        rig.log.replied(part("work", "last part"))
        assertEquals(1, rig.agents.single { it.lane == "work" }.unread, "one answer, two parts: one unread")
        rig.log.replied(part("assistant", "on screen"))
        assertEquals(0, rig.agents.single { it.lane == "assistant" }.unread)
        rig.log.showing(ChatFilter.Agent("work"))
        assertEquals(0, rig.view.unreadAll)
    }

    @Test
    fun `a refused lane marks the question not sent with the reason and never the code`() {
        val q = ask("deploy", "work")
        rig.log.refused(LaneRefusal(q, "lane_unrouted"))
        val mine = rig.messages.single()
        assertEquals(ChatState.NOT_SENT, mine.state)
        assertEquals(NotSentReason.LANE_UNROUTED, mine.notSent)
        rig.log.refused(LaneRefusal("01JOTHER0000000000000000000", "lane_forbidden"))
        assertEquals(NotSentReason.LANE_UNROUTED, rig.messages.single().notSent, "another id changes nothing")
    }

    @Test
    fun `a send that never left lists nothing and a lane the phone refused is listed as not sent`() {
        assertEquals(null, rig.log.asked("offline", null, ChatOrigin.TYPED, LinkSend.NotConnected))
        assertEquals(emptyList<ChatMessage>(), rig.messages)
        val refused = rig.log.asked("to gamma", "gamma", ChatOrigin.TYPED, LinkSend.LaneNotEnrolled)
        assertEquals(NotSentReason.LANE_NOT_ENROLLED, refused?.notSent)
        assertEquals(listOf(true), rig.messages.map { it.mine })
    }

    @Test
    fun `the All addressee is the home lane by default and the last picked agent by the setting`() {
        rig.log.showing(ChatFilter.Agent("work"))
        assertEquals(null, rig.log.addressee(ChatFilter.All))
        assertEquals("work", rig.log.addressee(ChatFilter.Agent("work")))
        assertEquals(null, rig.log.voiceAddressee())
        rig.log.update(ChatSettings(allWritesTo = Addressee.LAST_PICKED, voiceTo = Addressee.LAST_PICKED))
        assertEquals("work", rig.log.addressee(ChatFilter.All))
        assertEquals("work", rig.log.voiceAddressee())
    }
}
