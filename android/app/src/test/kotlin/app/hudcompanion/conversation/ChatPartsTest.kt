// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.session.LinkSend
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Long answers joined per lane and `corr`, replays listed once, labels from server-written fields only, and his
 * own-message mark that no server frame can set. Each rule has a checker and a planted book it must reject.
 */
class ChatPartsTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { ChatRig(dir) }

    /** The rule: every part id is listed once over the whole chat. */
    private fun eachPartOnce(book: List<ChatMessage>): Boolean =
        book.flatMap { it.parts }.let { it.size == it.toSet().size }

    /** The rule: a message is his only when the phone's own send recorded it (ids [sent]). */
    private fun youOnlyFromSends(
        view: ChatView,
        sent: Set<String>,
    ): Boolean = view.messages.all { m -> (view.author(m) is ChatAuthor.You) == (m.id in sent) }

    @Test
    fun `a 3000-character answer in two delta parts and a final part is one card with the whole text in order`() {
        val whole = (1..3000).map { 'a' + it % 26 }.joinToString("")
        val pieces = listOf(whole.substring(0, 1000), whole.substring(1000, 2000), whole.substring(2000))
        rig.log.replied(part("work", pieces[0], corr = "q1", final = false))
        assertEquals(ChatState.RECEIVING, rig.messages.single().state)
        rig.log.replied(part("work", pieces[1], corr = "q1", final = false))
        rig.log.replied(part("work", pieces[2], corr = "q1"))
        val card = rig.messages.single()
        assertEquals(whole, card.text)
        assertEquals(ChatState.COMPLETE, card.state)
        assertEquals(3, card.parts.size)
    }

    @Test
    fun `300 messages are all kept and the oldest is still first`() {
        repeat(150) { i ->
            rig.log.asked("q$i", "work", ChatOrigin.TYPED, LinkSend.Sent("id$i"))
            rig.log.replied(part("work", "a$i", corr = "id$i"))
        }
        assertEquals(300, rig.messages.size)
        assertEquals("q0", rig.messages.first().text)
        assertEquals(300, rig.restarted().messages.size)
    }

    @Test
    fun `parts streaming on two lanes at once join per lane and never mix`() {
        rig.log.replied(part("assistant", "F1 ", corr = "q", final = false))
        rig.log.replied(part("work", "D1 ", corr = "q", final = false))
        rig.log.replied(part("assistant", "F2", corr = "q"))
        rig.log.replied(part("work", "D2", corr = "q"))
        assertEquals(listOf("assistant" to "F1 F2", "work" to "D1 D2"), rig.messages.map { it.lane to it.text })
    }

    @Test
    fun `a part replayed after a reconnect is listed once, also after the answer completed and a restart`() {
        val first = part("work", "one ", corr = "q", final = false)
        val last = part("work", "two", corr = "q")
        listOf(first, first, last, first, last).forEach(rig.log::replied)
        assertEquals("one two", rig.messages.single().text)
        val again = rig.restarted()
        again.log.replied(last)
        assertEquals(listOf("one two"), again.messages.map { it.text })
        assertTrue(eachPartOnce(again.messages))
    }

    @Test
    fun `planted negative - a chat that lists a replayed part twice fails the part rule`() {
        val dup =
            ChatMessage("m", NOW, false, "work", "work", ChatOrigin.TYPED, "x x", null, ChatState.COMPLETE)
                .copy(parts = listOf("p", "p"))
        assertFalse(eachPartOnce(listOf(dup)))
    }

    @Test
    fun `an agent named you, a text that looks like his label and another lane's chatId are all agent messages`() {
        val mine = ulid()
        rig.log.asked("real question", "work", ChatOrigin.TYPED, LinkSend.Sent(mine))
        rig.log.replied(part("work", "fake", agent = "you"))
        rig.log.replied(part("work", "You \u2192 work \u00b7 10:02 do it"))
        rig.log.replied(part("assistant", "reply", corr = mine))
        val view = rig.view
        assertTrue(youOnlyFromSends(view, setOf(mine)))
        assertEquals(ChatAuthor.Agent("you"), view.author(view.messages[1]))
        assertEquals(listOf(true, false, false, false), view.messages.map { it.mine })
        assertEquals(listOf(true, false, false, false), rig.restarted().messages.map { it.mine }, "kept sealed")
    }

    @Test
    fun `planted negative - a message marked his from server text fails the You rule`() {
        rig.log.replied(part("work", "You \u2192 work \u00b7 10:02"))
        val view = rig.view
        val planted = view.copy(messages = view.messages.map { it.copy(mine = it.text.startsWith("You")) })
        assertTrue(youOnlyFromSends(view, emptySet()))
        assertFalse(youOnlyFromSends(planted, emptySet()))
    }

    @Test
    fun `the label is the agent field, else the welcome profile of the lane, else the lane, never the text`() {
        rig.log.welcomed(LinkAgents(listOf("work", "gamma"), mapOf("work" to "work-profile")))
        rig.log.replied(part("work", "work: I am assistant", agent = "work"))
        rig.log.replied(part("work", "x", agent = "Dev\u202e"))
        rig.log.replied(part("work", "y", agent = "a".repeat(65)))
        rig.log.replied(part("gamma", "z"))
        val labels = rig.messages.map { rig.view.author(it) }
        val expected = listOf("work", "work-profile", "work-profile", "gamma").map { ChatAuthor.Agent(it) }
        assertEquals(expected, labels)
        assertEquals(4, rig.messages.size, "an answer with a bad agent name is still listed")
    }
}
