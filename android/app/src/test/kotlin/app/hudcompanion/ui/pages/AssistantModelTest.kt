// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.384b (PS-30): the Assistant page's states, as the pure function of the conversation state they are. */
class AssistantModelTest {
    private val up = LinkStatus(connected = true)
    private val asked = ConversationEntry("what is up", asked = true)
    private val answer = ConversationEntry("all well", asked = false)

    private fun state(
        vararg entries: ConversationEntry,
        sentId: String? = null,
        refusal: String? = null,
        link: LinkStatus = up,
    ) = ConversationState(link = link, sentId = sentId, entries = entries.toList(), refusal = refusal)

    @Test
    fun `no entries is the empty state, entries are not`() {
        assertTrue(assistantUi(state(), available = true).empty)
        assertFalse(assistantUi(state(asked), available = true).empty)
    }

    @Test
    fun `questions are bubbles and answers are cards, oldest first so the newest sits at the bottom`() {
        val items = assistantUi(state(asked, answer, asked.copy(text = "and now")), available = true).items
        assertEquals(
            listOf(
                AssistantItem.Question("what is up", null),
                AssistantItem.Answer("all well"),
                AssistantItem.Question("and now", null),
            ),
            items,
        )
    }

    @Test
    fun `the Sent marker sits under the last question only, and only once a message left`() {
        val two = state(asked, answer, asked.copy(text = "and now"), sentId = "m2")
        val items = assistantUi(two, available = true).items
        assertNull((items[0] as AssistantItem.Question).marker)
        assertEquals(AssistantMarker.Sent, (items[2] as AssistantItem.Question).marker)
        assertNull((assistantUi(state(asked), available = true).items[0] as AssistantItem.Question).marker)
    }

    @Test
    fun `a refusal turns the marker into Not sent with the code in words`() {
        fun marker(code: String): AssistantMarker? {
            val shown = state(asked, sentId = "m1", refusal = code)
            return (assistantUi(shown, available = true).items[0] as AssistantItem.Question).marker
        }
        assertEquals(AssistantMarker.NotSent(RefusalWords.UNROUTED), marker("lane_unrouted"))
        assertEquals(AssistantMarker.NotSent(RefusalWords.FORBIDDEN), marker("lane_forbidden"))
        assertEquals(AssistantMarker.NotSent(RefusalWords.OTHER), marker("anything_else"))
    }

    private fun markers(shown: ConversationState) =
        assistantUi(shown, available = true).items.filterIsInstance<AssistantItem.Question>().map { it.marker }

    @Test
    fun `an answer keeps the Sent marker under the last question`() {
        val answered = ConversationState(link = up).asked("what is up", "m1").answered("all well")
        assertEquals(listOf<AssistantMarker?>(AssistantMarker.Sent), markers(answered))
    }

    @Test
    fun `after a refusal a new question moves the marker to it and the refused one has none`() {
        val refused = ConversationState(link = up).asked("first", "m1").refused(LaneRefusal("m1", "lane_forbidden"))
        assertEquals(listOf<AssistantMarker?>(AssistantMarker.NotSent(RefusalWords.FORBIDDEN)), markers(refused))
        val again = refused.asked("second", "m2")
        assertEquals(listOf(null, AssistantMarker.Sent), markers(again))
    }

    @Test
    fun `a refusal is worded by one string per reason`() {
        assertEquals(R.string.app_assistant_refused_unrouted, refusalWordRes(RefusalWords.UNROUTED))
        assertEquals(R.string.app_assistant_refused_forbidden, refusalWordRes(RefusalWords.FORBIDDEN))
        assertEquals(R.string.app_assistant_refused_other, refusalWordRes(RefusalWords.OTHER))
    }

    @Test
    fun `a blank text never enables Send, and the offline caption does not depend on the text`() {
        listOf("", " ", "\n\t ").forEach { assertFalse(sendEnabled(state(), available = true, text = it), "[$it]") }
        assertFalse(assistantUi(state(), available = true).offline, "a live link with an empty field is not offline")
        assertTrue(state().linkOpen(available = true))
        assertFalse(state().copy(revoked = true).linkOpen(available = true))
    }

    @Test
    fun `offline is every state in which Send cannot leave, with a message or not`() {
        assertFalse(assistantUi(state(), available = true).offline)
        assertTrue(assistantUi(state(), available = false).offline)
        assertTrue(assistantUi(state(link = LinkStatus()), available = true).offline)
        assertTrue(assistantUi(state(link = up.copy(fault = LinkFault.PERSIST_FAILED)), available = true).offline)
        assertTrue(assistantUi(state().copy(revoked = true), available = true).offline)
    }

    @Test
    fun `Send is enabled for a typed text on a live link only`() {
        assertTrue(sendEnabled(state(), available = true, text = "hi"))
        assertFalse(sendEnabled(state(), available = true, text = ""))
        assertFalse(sendEnabled(state(link = LinkStatus()), available = true, text = "hi"))
        assertFalse(sendEnabled(state(), available = false, text = "hi"))
    }

    @Test
    fun `eight dp between a question and its answer, sixteen between pairs, none above the first`() {
        val q = AssistantItem.Question("q", null)
        val a = AssistantItem.Answer("a")
        assertEquals(0, gapAboveDp(null, q))
        assertEquals(8, gapAboveDp(q, a))
        assertEquals(16, gapAboveDp(a, q))
        assertEquals(16, gapAboveDp(q, q))
    }

    @Test
    fun `the sizes of PS-30 come out as the spec says`() {
        assertEquals(48, AssistantGeometry.SEND_DP)
        assertEquals(24, AssistantGeometry.SEND_GLYPH_DP)
        assertEquals(72, AssistantGeometry.STRIP_DP)
        assertEquals(48, AssistantGeometry.EMPTY_ICON_DP)
        assertEquals(16, AssistantGeometry.MARKER_ICON_DP)
        assertEquals(12, AssistantGeometry.BUBBLE_RADIUS_DP)
        assertEquals(12, AssistantGeometry.BUBBLE_SIDE_DP, "padding 12 on the sides (2a)")
        assertEquals(8, AssistantGeometry.BUBBLE_VERTICAL_DP, "padding 8 top and bottom (2a)")
        assertEquals(4, AssistantGeometry.MARKER_GAP_DP, "the marker sits 4 below the bubble (2c)")
        assertEquals(304, AssistantGeometry.bubbleMaxDp(380))
        assertEquals(262, AssistantGeometry.bubbleMaxDp(328))
    }

    private val strings = File(androidRoot, "app/src/main/res/values/strings_assistant.xml").readText()

    private fun word(key: String) = Regex("""<string name="$key">([^<]*)</string>""").find(strings)?.groupValues?.get(1)

    @Test
    fun `the words of the states are the spec's and no raw lane code is a word`() {
        assertEquals("Ask on your glasses or type here", word("app_assistant_empty_title"))
        assertEquals("Answers stay on this phone.", word("app_assistant_empty_body"))
        assertEquals(
            "No connection. Your question can be sent when the link is back.",
            word("app_assistant_offline"),
        )
        assertEquals("Not sent — %1\$s", word("app_assistant_not_sent"))
        assertEquals("no agent takes this", word("app_assistant_refused_unrouted"))
        assertEquals("not allowed", word("app_assistant_refused_forbidden"))
        assertEquals("not accepted", word("app_assistant_refused_other"))
        assertEquals("Retry", word("app_assistant_retry"))
        assertEquals("Type a question", word("app_assistant_hint"))
        assertEquals("Send", word("app_assistant_send"))
        assertEquals("Sent", word("app_assistant_sent"))
        assertEquals("You asked: %1\$s", word("app_assistant_asked"))
        assertEquals("Answer: %1\$s", word("app_assistant_answer"))
        assertFalse(strings.contains("lane_"))
        assertFalse(strings.contains("Refused:"))
    }
}
