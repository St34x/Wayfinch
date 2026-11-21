// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Edge cases of the Prototype screen's in-memory conversation list: bounds, literal text, bursts, `Revoked`. */
class ProtoHistoryEdgeTest {
    private val rig = ProtoRig()
    private val entries: List<ConversationEntry> get() = rig.controller.ui.value.entries

    @AfterEach
    fun close() = rig.close()

    private fun up() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
    }

    private fun exchange(
        question: String,
        answer: String,
    ) {
        assertTrue(rig.controller.send(question))
        rig.link.answer(answer)
        rig.await("answer listed") { entries.lastOrNull() == ConversationEntry(answer, false) }
    }

    private fun pairs(range: IntRange): List<ConversationEntry> =
        range.flatMap { listOf(ConversationEntry("q$it", true), ConversationEntry("a$it", false)) }

    @Test
    fun `a fresh screen has an empty list`() {
        assertEquals(emptyList<ConversationEntry>(), entries)
        up()
        assertEquals(emptyList<ConversationEntry>(), entries)
    }

    @Test
    fun `exactly 50 entries are all kept`() {
        up()
        (1..25).forEach { exchange("q$it", "a$it") }
        assertEquals(EARLIER_LIMIT, entries.size)
        assertEquals(pairs(1..25), entries)
    }

    @Test
    fun `the 51st entry drops nothing, no count limit applies`() {
        up()
        (1..25).forEach { exchange("q$it", "a$it") }
        assertTrue(rig.controller.send("q26"))
        assertEquals(EARLIER_LIMIT + 1, entries.size)
        assertEquals(ConversationEntry("q1", true), entries.first())
        assertEquals(pairs(1..25) + ConversationEntry("q26", true), entries)
    }

    @Test
    fun `a very long entry stays whole and a short one after it is not affected`() {
        up()
        val long = "x".repeat(LONG_TEXT)
        assertTrue(rig.controller.send("q"))
        rig.link.answer(long)
        rig.await("long answer listed") { entries.size == 2 }
        assertEquals(LONG_TEXT, entries.last().text.length)
        assertEquals(long, entries.last().text)
        rig.link.answer("short")
        rig.await("short answer listed") { entries.size == 3 }
        assertEquals(ConversationEntry("short", false), entries.last())
    }

    @Test
    fun `markdown, links, intent urls and html stay literal in the list`() {
        up()
        val literal =
            listOf(
                "**bold** _it_ `code` # head",
                "[click](https://example.org/x) https://example.org www.example.org",
                "intent://scan/#Intent;scheme=zxing;package=com.example;end",
                "<a href=\"https://example.org\">go</a> <b>x</b> &amp; &lt;i&gt;",
                "tel:+49123456 mailto:a@example.org javascript:alert(1)",
            )
        literal.forEach { exchange(it, it) }
        assertEquals(literal.flatMap { listOf(ConversationEntry(it, true), ConversationEntry(it, false)) }, entries)
    }

    @Test
    fun `a burst of sends and answers keeps order and every entry`() {
        up()
        (1..60).forEach { assertTrue(rig.controller.send("q$it")) }
        assertEquals((1..60).map { "q$it" }, rig.link.sent.toList())
        assertEquals((1..60).map { ConversationEntry("q$it", true) }, entries.filter { it.asked })
        (1..60).forEach { rig.link.answer("a$it") }
        rig.await("last answer listed") { entries.lastOrNull() == ConversationEntry("a60", false) }
        val all = (1..60).map { ConversationEntry("q$it", true) } + (1..60).map { ConversationEntry("a$it", false) }
        assertEquals(all, entries, "no count limit: nothing dropped")
        assertEquals(60, rig.link.sent.size)
    }

    @Test
    fun `the same text twice gives two entries`() {
        up()
        exchange("again", "same")
        exchange("again", "same")
        assertEquals(4, entries.size)
    }

    @Test
    fun `a refused send leaves the list as it was`() {
        up()
        exchange("q", "a")
        val before = entries
        assertFalse(rig.controller.send(""))
        assertFalse(rig.controller.send(" ".repeat(MAX_SEND_BYTES + 1)), "white space only")
        assertEquals(before, entries)
    }

    @Test
    fun `after Revoked nothing is listed again, not a send, not an answer, and the glasses get nothing`() {
        up()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTED)
        exchange("q", "a")
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        rig.settle()
        val shownBefore = rig.shown().size
        assertEquals(emptyList<ConversationEntry>(), entries)
        assertFalse(rig.controller.send("after"))
        rig.link.answer("late 1")
        rig.link.answer("late 2")
        rig.settle()
        assertEquals(emptyList<ConversationEntry>(), entries)
        assertEquals(shownBefore, rig.shown().size)
        assertEquals("", rig.controller.ui.value.answer)
    }

    @Test
    fun `a second observer of the controller reads the same list after the first one is gone`() {
        up()
        exchange("kept q", "kept a")
        val firstView = entries
        val secondView = rig.controller.ui.value.entries
        assertEquals(firstView, secondView)
        assertEquals(listOf(ConversationEntry("kept q", true), ConversationEntry("kept a", false)), secondView)
    }

    private companion object {
        const val EARLIER_LIMIT = 50 // the count the list used to keep: the 51st entry now drops nothing
        const val LONG_TEXT = 200_000
        const val MAX_SEND_BYTES = 2000 // the old cut (T1.454 removed it): a long blank text is still refused
    }
}
