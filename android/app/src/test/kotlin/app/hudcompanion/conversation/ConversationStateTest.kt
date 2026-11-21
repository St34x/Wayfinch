// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.384a: the pure rules of the conversation list: no count limit, order, refusals, `Revoked`, sending. */
class ConversationStateTest {
    private val up = ConversationState(link = LinkStatus(connected = true))

    private fun exchanges(range: IntRange): ConversationState =
        range.fold(up) { state, i -> state.asked("q$i", "id$i").answered("a$i") }

    private fun pairs(range: IntRange): List<ConversationEntry> =
        range.flatMap { listOf(ConversationEntry("q$it", true), ConversationEntry("a$it", false)) }

    @Test
    fun `600 entries are all kept in order and none drops`() {
        val state = exchanges(1..300)
        assertEquals(pairs(1..300), state.entries)
        assertEquals("q1", state.entries.first().text)
        assertEquals(ConversationEntry("a300", false), state.entries.last())
    }

    @Test
    fun `the 51st entry drops nothing where the list used to cut`() {
        val full = exchanges(1..25)
        assertEquals(pairs(1..25), full.entries)
        val next = full.asked("q26", "id26")
        assertEquals(pairs(1..25) + ConversationEntry("q26", true), next.entries)
    }

    @Test
    fun `the same text twice gives two entries and a very long one stays whole`() {
        val twice =
            up
                .asked("again", "a")
                .answered("same")
                .asked("again", "b")
                .answered("same")
        assertEquals(4, twice.entries.size)
        val long = "x".repeat(LONG_TEXT)
        assertEquals(
            long,
            up
                .answered(long)
                .entries
                .single()
                .text,
        )
    }

    @Test
    fun `a question holds the text and the id and an answer frees the field`() {
        val asked = up.asked("what is up", "id1")
        assertEquals("what is up", asked.held)
        assertEquals("id1", asked.sentId)
        val answered = asked.answered("fine")
        assertEquals(null, answered.held)
        assertEquals("id1", answered.sentId, "the Sent mark stays for the id a late refusal names")
    }

    @Test
    fun `a lane refusal shows only for the id of the last sent text and an answer clears it`() {
        val asked = up.asked("question", "id2")
        assertSame(asked, asked.refused(LaneRefusal("id1", "lane_unrouted")), "an older id changes nothing")
        val refused = asked.refused(LaneRefusal("id2", "lane_unrouted"))
        assertEquals("lane_unrouted", refused.refusal)
        assertEquals("question", refused.held, "a refused text stays in the field")
        assertEquals(null, refused.answered("a").refusal)
        assertEquals(null, refused.asked("again", "id3").refusal)
    }

    @Test
    fun `Revoked clears the list, the field and the marks, keeps the link status and is final for the state`() {
        val state = exchanges(1..3).asked("pending", "id9").refused(LaneRefusal("id9", "x"))
        val gone = state.revokedNow()
        assertEquals(emptyList<ConversationEntry>(), gone.entries)
        assertEquals(null, gone.held)
        assertEquals(null, gone.sentId)
        assertEquals(null, gone.refusal)
        assertTrue(gone.revoked)
        assertEquals(state.link, gone.link)
        assertFalse(gone.canSend("after", available = true))
    }

    @Test
    fun `linkOpen is the link part of canSend, with no rule on the text`() {
        assertTrue(up.linkOpen(available = true))
        assertFalse(up.linkOpen(available = false))
        assertFalse(up.copy(revoked = true).linkOpen(available = true))
        assertFalse(ConversationState().linkOpen(available = true))
        assertFalse(up.copy(link = up.link.copy(fault = LinkFault.PERSIST_FAILED)).linkOpen(available = true))
        assertFalse(up.canSend("   ", available = true), "a blank text is not a question")
        assertFalse(up.canSend("\n\t", available = true))
    }

    @Test
    fun `canSend needs a link, no revocation, a connection without error and text that is not empty`() {
        assertTrue(up.canSend("hello", available = true))
        assertFalse(up.canSend("hello", available = false), "the owner has no link")
        assertFalse(up.copy(revoked = true).canSend("hello", available = true))
        assertFalse(ConversationState().canSend("hello", available = true), "not connected")
        val broken = up.copy(link = LinkStatus(connected = true, fault = LinkFault.PERSIST_FAILED))
        assertFalse(broken.canSend("hello", available = true), "connected with a fault")
        assertFalse(up.canSend("", available = true))
    }

    @Test
    fun `there is no size limit, in bytes or characters`() {
        assertTrue(up.canSend("y".repeat(2001), available = true))
        assertTrue(up.canSend("y".repeat(200_000), available = true))
        val threeBytes = "\u20ac" // one character, three bytes
        assertTrue(up.canSend(threeBytes.repeat(667), available = true), "2001 bytes")
        assertTrue(up.canSend(threeBytes.repeat(70_000), available = true), "210 000 bytes")
    }

    private companion object {
        const val LONG_TEXT = 200_000
    }
}
