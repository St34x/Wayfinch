// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.384c QA: PS-30 (`10-phone-screens.md` section 8) read from the spec text, not from the dev's tests: the words,
 * the marker rules, the offline / empty / blocked-send rules, the gaps and the sizes.
 */
class AssistantSpecQaTest {
    private val up = LinkStatus(connected = true)

    private fun fresh(link: LinkStatus = up) = ConversationState(link = link)

    private fun questions(ui: AssistantUi) = ui.items.filterIsInstance<AssistantItem.Question>()

    private fun markerOfLast(state: ConversationState) = questions(assistantUi(state, available = true)).last().marker

    private val strings = File(androidRoot, "app/src/main/res/values/strings_assistant.xml").readText()

    private fun keys() = Regex("""<string name="([a-z_]+)"""").findAll(strings).map { it.groupValues[1] }.toList()

    private fun word(key: String) = Regex("""<string name="$key">([^<]*)</string>""").find(strings)?.groupValues?.get(1)

    // ---- the words (spec text under the table of section 8) ----

    @Test
    fun `the spec's states are worded exactly and each refusal reads as one lower-case phrase without a code`() {
        assertEquals("Ask on your glasses or type here", word("app_assistant_empty_title"))
        assertEquals("Answers stay on this phone.", word("app_assistant_empty_body"))
        assertEquals("No connection. Your question can be sent when the link is back.", word("app_assistant_offline"))
        assertEquals("no agent takes this", word("app_assistant_refused_unrouted"))
        assertEquals("not allowed", word("app_assistant_refused_forbidden"))
        assertEquals("Not sent \u2014 %1\$s", word("app_assistant_not_sent"))
        assertEquals("Retry", word("app_assistant_retry"))
        listOf("unrouted", "forbidden", "other").forEach {
            val shown = word("app_assistant_refused_$it").orEmpty()
            assertTrue(shown.isNotBlank() && '_' !in shown && "lane" !in shown, "[$shown]")
        }
    }

    @Test
    fun `the marker line reads Not sent, a dash and the reason for every reason and never the lane code`() {
        val line = word("app_assistant_not_sent").orEmpty()
        RefusalWords.entries.forEach {
            val reason = word(refusalKey(it)).orEmpty()
            val shown = line.replace("%1\$s", reason)
            assertTrue(shown.startsWith("Not sent \u2014 "), shown)
            assertFalse(shown.contains("lane_") || shown.contains("Refused"), shown)
            assertTrue(shown.endsWith(reason) && reason.isNotEmpty(), shown)
        }
    }

    private fun refusalKey(why: RefusalWords) =
        when (why) {
            RefusalWords.UNROUTED -> "app_assistant_refused_unrouted"
            RefusalWords.FORBIDDEN -> "app_assistant_refused_forbidden"
            RefusalWords.OTHER -> "app_assistant_refused_other"
            RefusalWords.NO_CONNECTION -> "app_assistant_refused_offline"
            RefusalWords.TOO_LARGE -> "app_assistant_refused_too_large"
            RefusalWords.SERVER_FULL -> "app_assistant_refused_server_full"
            RefusalWords.UPLOAD_FAILED -> "app_assistant_refused_upload_failed"
            RefusalWords.FILE_GONE -> "app_assistant_refused_file_gone"
        }

    @Test
    fun `the resource constants the model hands to the view are the ones the xml defines, one per reason`() {
        val ids = RefusalWords.entries.map { refusalWordRes(it) }
        assertEquals(RefusalWords.entries.size, ids.toSet().size, "three reasons, three different strings")
        assertEquals(R.string.app_assistant_refused_unrouted, refusalWordRes(RefusalWords.UNROUTED))
        assertNotEquals(R.string.app_assistant_refused_other, refusalWordRes(RefusalWords.FORBIDDEN))
        val declared = keys().toSet()
        assertTrue(declared.containsAll(RefusalWords.entries.map { refusalKey(it) }), "$declared")
        val prefixed = keys().all { it.startsWith("app_assistant_") || it.startsWith("app_agents_") }
        assertTrue(prefixed, "the tab and its agent list share the file: ${keys()}")
        assertEquals(keys().size, keys().toSet().size, "no key twice")
    }

    @Test
    fun `an unknown, empty, upper-case or padded lane code is Other and never UNROUTED or FORBIDDEN by accident`() {
        assertEquals(RefusalWords.UNROUTED, refusalWords("lane_unrouted"))
        assertEquals(RefusalWords.FORBIDDEN, refusalWords("lane_forbidden"))
        listOf("", " ", "LANE_UNROUTED", "lane_unrouted ", "unrouted", "lane_forbidden\n", "lane_", "403").forEach {
            assertEquals(RefusalWords.OTHER, refusalWords(it), "[$it]")
        }
    }

    // ---- marker rules (2c) ----

    @Test
    fun `no message left yet means no marker, whatever the refusal field holds`() {
        val untouched = fresh().copy(entries = listOf(ConversationEntry("q", true)), refusal = "lane_forbidden")
        assertNull(markerOfLast(untouched))
        assertNull(markerOfLast(fresh().copy(entries = listOf(ConversationEntry("q", true)))))
    }

    @Test
    fun `the marker is under the last question even when answers follow it, and under no other row`() {
        val start = fresh().asked("one", "m1").answered("a1")
        val state = start.asked("two", "m2").answered("a2").answered("a3")
        val ui = assistantUi(state, available = true)
        assertEquals(5, ui.items.size)
        val marked = ui.items.withIndex().filter { (it.value as? AssistantItem.Question)?.marker != null }
        assertEquals(listOf(2), marked.map { it.index }, "only the second question, index 2")
        assertTrue(ui.items.filterIsInstance<AssistantItem.Answer>().size == 3)
    }

    @Test
    fun `a refusal for another id changes nothing, the refusal for the sent id turns Sent into Not sent`() {
        val sent = fresh().asked("hi", "m1")
        assertEquals(AssistantMarker.Sent, markerOfLast(sent))
        assertEquals(AssistantMarker.Sent, markerOfLast(sent.refused(LaneRefusal("other", "lane_forbidden"))))
        val refused = sent.refused(LaneRefusal("m1", "lane_unrouted"))
        assertEquals(AssistantMarker.NotSent(RefusalWords.UNROUTED), markerOfLast(refused))
    }

    @Test
    fun `an answer after a refusal clears Not sent and a Retry send moves the Sent mark to the new question`() {
        val refused = fresh().asked("hi", "m1").refused(LaneRefusal("m1", "lane_forbidden"))
        assertEquals(AssistantMarker.Sent, markerOfLast(refused.answered("fine")))
        val retried = refused.asked("hi", "m2")
        assertEquals(listOf(null, AssistantMarker.Sent), questions(assistantUi(retried, true)).map { it.marker })
        assertEquals("hi", questions(assistantUi(retried, true)).last().text)
    }

    @Test
    fun `a late refusal of the first question does not touch the marker of the second`() {
        val two = fresh().asked("first", "m1").asked("second", "m2").refused(LaneRefusal("m1", "lane_forbidden"))
        assertEquals(listOf(null, AssistantMarker.Sent), questions(assistantUi(two, true)).map { it.marker })
    }

    @Test
    fun `the list keeps every row, still oldest first, and the marker follows the newest question`() {
        val state = (1..40).fold(fresh()) { s, i -> s.asked("q$i", "m$i").answered("a$i") }.asked("last", "mx")
        val ui = assistantUi(state, available = true)
        assertEquals(81, ui.items.size, "no count limit")
        assertEquals(AssistantItem.Question("last", AssistantMarker.Sent), ui.items.last())
        assertEquals(1, questions(ui).count { it.marker != null })
        assertFalse(ui.empty)
    }

    @Test
    fun `answers are cards with the text as given, questions are bubbles with the text as given`() {
        val odd = "  <b>bold</b> %s %1\$s \n line\t\u202e "
        val ui = assistantUi(fresh().asked(odd, "m1").answered(odd), available = true)
        assertEquals(AssistantItem.Question(odd, AssistantMarker.Sent), ui.items[0])
        assertEquals(AssistantItem.Answer(odd), ui.items[1])
    }

    // ---- empty, offline and blocked-send rules ----

    @Test
    fun `empty means no entries only, offline means no text could leave only, the two are independent`() {
        listOf(true, false).forEach { available ->
            val ui = assistantUi(fresh(), available)
            assertTrue(ui.empty && ui.items.isEmpty())
            assertEquals(!available, ui.offline)
        }
        val full = fresh().asked("q", "m1")
        assertFalse(assistantUi(full, available = true).empty)
        assertTrue(assistantUi(full, available = false).empty.not() && assistantUi(full, available = false).offline)
    }

    @Test
    fun `Send and the offline caption agree over every combination of owner, revoke and link state`() {
        val links =
            listOf(
                LinkStatus(),
                up,
                up.copy(fault = LinkFault.FLAG_UNREADABLE),
                up.copy(fault = LinkFault.PERSIST_FAILED),
                up.copy(refused = RefuseReason.TOKEN_MISSING),
                LinkStatus(fault = LinkFault.PERSIST_FAILED),
            )
        val flags = listOf(true, false)
        val cases = links.flatMap { link -> flags.flatMap { a -> flags.map { r -> Triple(link, a, r) } } }
        assertEquals(24, cases.size)
        cases.forEach { (link, available, revoked) ->
            val state = fresh(link).copy(revoked = revoked)
            val live = available && !revoked && link.connected && link.refused == null && link.fault == null
            assertEquals(!live, assistantUi(state, available).offline, "$link $available $revoked")
            assertEquals(live, sendEnabled(state, available, "hello"), "$link $available $revoked")
            assertFalse(sendEnabled(state, available, ""), "empty text, $link $available $revoked")
        }
    }

    @Test
    fun `a blocked send is blocked for text that is only white space and open for text that has any other character`() {
        listOf("", " ", "\n", "\t\t", " \n \t ", "\u2003", "\u3000").forEach {
            assertFalse(sendEnabled(fresh(), true, it), "[$it]")
        }
        listOf("a", " a ", "\n?\n", "\u00e9", "0").forEach { assertTrue(sendEnabled(fresh(), true, it), "[$it]") }
    }

    @Test
    fun `there is no byte limit on a question (T1-454)`() {
        assertTrue(sendEnabled(fresh(), true, "a".repeat(2001)))
        assertTrue(sendEnabled(fresh(), true, "\u00e9".repeat(1001)), "2002 bytes")
        assertTrue(sendEnabled(fresh(), true, "\u20ac".repeat(667)), "667 x 3 bytes = 2001")
        assertTrue(sendEnabled(fresh(), true, "\u20ac".repeat(70_000)), "210 000 bytes")
    }

    @Test
    fun `a held text after a send or a refusal does not block the next send`() {
        val held = fresh().asked("first", "m1")
        assertEquals("first", held.held)
        assertTrue(sendEnabled(held, true, "second"))
        assertTrue(sendEnabled(held.refused(LaneRefusal("m1", "lane_forbidden")), true, "first"))
        assertFalse(assistantUi(held, true).offline)
    }

    @Test
    fun `revoked is empty and offline at once and lists nothing, even after a conversation`() {
        val gone = fresh().asked("q", "m1").answered("a").revokedNow()
        val ui = assistantUi(gone, available = true)
        assertTrue(ui.empty && ui.offline && ui.items.isEmpty())
        assertFalse(sendEnabled(gone, true, "hi"))
        assertNull(gone.sentId)
    }

    // ---- gaps and sizes (spec: 8 between a question and its answer, 16 between pairs; 2a, 2c, 3, 3b) ----

    @Test
    fun `the gaps of a mixed list are 8 between a question and its answer and 16 everywhere else`() {
        val q = AssistantItem.Question("q", null)
        val a = AssistantItem.Answer("a")
        val list = listOf(q, a, q, a, q, q, a, a, q)
        val gaps = list.mapIndexed { i, item -> gapAboveDp(list.getOrNull(i - 1), item) }
        assertEquals(listOf(0, 8, 16, 8, 16, 16, 8, 16, 16), gaps)
        assertEquals(8, Space.GROUP_DP)
        assertEquals(16, Space.BETWEEN_GROUPS_DP)
    }

    @Test
    fun `the sizes of the spec rows come out of the geometry`() {
        assertEquals(48, AssistantGeometry.SEND_DP, "3b: 48 x 48")
        assertTrue(AssistantGeometry.SEND_DP >= Size.Phone.TOUCH_MIN_DP)
        assertEquals(24, AssistantGeometry.SEND_GLYPH_DP, "3b: glyph send 24")
        assertEquals(72, AssistantGeometry.STRIP_DP, "3: strip 72")
        assertEquals(48, AssistantGeometry.EMPTY_ICON_DP, "empty: icon chat 48")
        assertEquals(16, AssistantGeometry.MARKER_ICON_DP, "2c: icon 16")
        assertEquals(12, AssistantGeometry.BUBBLE_RADIUS_DP, "2a: radius 12")
        assertEquals(Radius.CONTAINER_DP, AssistantGeometry.BUBBLE_RADIUS_DP)
        assertEquals(12, AssistantGeometry.BUBBLE_SIDE_DP, "2a: padding 12 sides")
        assertEquals(8, AssistantGeometry.BUBBLE_VERTICAL_DP, "2a: 8 top and bottom")
        assertEquals(4, AssistantGeometry.MARKER_GAP_DP, "2c: 4 below the bubble")
        assertTrue(AssistantGeometry.SEND_GLYPH_DP < AssistantGeometry.SEND_DP, "the glyph sits inside the button")
        assertEquals(48, AssistantGeometry.STRIP_DP - 2 * 12, "strip 72 = 12 + 48 + 12 (3b sits at strip + 12)")
    }

    @Test
    fun `a bubble is at most 80 percent of the content, 304 at 412 and about 264 at 360`() {
        assertEquals(304, AssistantGeometry.bubbleMaxDp(412 - 2 * Space.Phone.MARGIN_DP))
        assertTrue(AssistantGeometry.bubbleMaxDp(360 - 2 * Space.Phone.MARGIN_DP) in 262..264)
        var last = -1
        for (content in 0..600) {
            val max = AssistantGeometry.bubbleMaxDp(content)
            assertTrue(max <= content && max >= last && max * 100 <= content * 80, "content $content -> $max")
            last = max
        }
    }
}
