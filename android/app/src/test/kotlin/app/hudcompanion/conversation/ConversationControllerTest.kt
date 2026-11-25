// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.service.LinkChange
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** T1.384a: the controller over a fake link: one collector, the list, `Revoked`, the watcher, no text out. */
class ConversationControllerTest {
    private val rig = ConversationRig()

    @AfterEach
    fun close() = rig.close()

    private val link get() = rig.link
    private val entries get() = rig.entries

    @Test
    fun `a question is listed when it is sent, a refused send adds nothing, the answer follows`() {
        rig.controller.attach(link)
        assertFalse(rig.controller.send("link is down", available = true, via = link))
        assertEquals(emptyList<String>(), link.attempts, "a down link is not even asked")
        assertEquals(emptyList<ConversationEntry>(), entries)
        rig.up()
        assertTrue(rig.controller.send("first", available = true, via = link))
        assertEquals(listOf(ConversationEntry("first", true)), entries)
        assertEquals("first", rig.store.value.held)
        link.answer("reply")
        rig.await("answer listed") { entries.size == 2 }
        assertEquals(ConversationEntry("reply", false), entries.last())
        assertNull(rig.store.value.held, "an answer frees the field")
    }

    @Test
    fun `nothing is sent without a link object or while the owner says it is not available`() {
        rig.up()
        assertFalse(rig.controller.send("q", available = false, via = link))
        assertFalse(rig.controller.send("q", available = true, via = null))
        assertEquals(emptyList<String>(), link.attempts)
        assertEquals(emptyList<ConversationEntry>(), entries)
    }

    @Test
    fun `a second attach of the same link collects nothing twice`() {
        rig.up()
        rig.controller.attach(link)
        rig.controller.attach(link)
        link.answer("one")
        rig.await("answer listed") { entries.isNotEmpty() }
        rig.settle()
        assertEquals(1, link.messageCollectors.get(), "a second collector would steal frames from the first")
        assertEquals(1, entries.size, "a second collector took the answer twice")
        assertEquals(listOf("one"), rig.answers)
    }

    @Test
    fun `the answer is in the list when the owner is told of it`() {
        rig.up()
        rig.controller.send("question", available = true, via = link)
        link.answer("the answer")
        rig.await("owner told") { rig.answers.isNotEmpty() }
        assertEquals(ConversationEntry("the answer", false), rig.listAtAnswer.single().last())
    }

    @Test
    fun `a lane refusal is shown for the last sent id only`() {
        rig.up()
        rig.controller.send("question", available = true, via = link)
        link.lanes.trySend(LaneRefusal("not-mine", "lane_forbidden"))
        link.lanes.trySend(LaneRefusal("id1", "lane_unrouted"))
        rig.await("refusal shown") { rig.store.value.refusal == "lane_unrouted" }
        assertEquals("question", rig.store.value.held, "a refused text stays in the field")
    }

    @Test
    fun `a burst of sends and answers keeps order and every entry`() {
        rig.up()
        (1..60).forEach { assertTrue(rig.controller.send("q$it", available = true, via = link)) }
        assertEquals((1..60).map { "q$it" }, link.sent.toList())
        assertEquals((1..60).map { ConversationEntry("q$it", true) }, entries)
        (1..60).forEach { link.answer("a$it") }
        rig.await("last answer listed") { entries.lastOrNull() == ConversationEntry("a60", false) }
        val all = (1..60).map { ConversationEntry("q$it", true) } + (1..60).map { ConversationEntry("a$it", false) }
        assertEquals(all, entries, "no count limit: nothing dropped")
    }

    // The list holds the text as received: Markdown is rendered in the view only, so the stored text never changes.
    @Test
    fun `markdown, links, intent urls and html stay literal in the list, rendering is the view's job`() {
        rig.up()
        val literal =
            listOf(
                "**bold** _it_ `code` # head",
                "[click](https://example.org/x) https://example.org www.example.org",
                "intent://scan/#Intent;scheme=zxing;package=com.example;end",
                "<a href=\"https://example.org\">go</a> <b>x</b> &amp; &lt;i&gt;",
                "tap Allow tel:+491****3456 mailto:a@example.org javascript:alert(1)",
            )
        literal.forEach { rig.exchange(it, it) }
        assertEquals(literal.flatMap { listOf(ConversationEntry(it, true), ConversationEntry(it, false)) }, entries)
    }

    @Test
    fun `no entry text reaches stdout or stderr`() {
        val planted = listOf("planted", "entry", "7f3a").joinToString("-")
        val out = ByteArrayOutputStream()
        val (oldOut, oldErr) = System.out to System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(out, true))
        try {
            rig.up()
            rig.exchange("ask $planted", "reply $planted")
            link.lanes.trySend(LaneRefusal("id1", "lane_forbidden"))
            link.status.value = LinkStatus(LinkState.REVOKED)
            rig.await("revoked") { rig.controller.revoked }
            rig.settle()
        } finally {
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        assertFalse(out.toString().contains(planted), "entry text on stdout or stderr")
    }

    @Test
    fun `Revoked clears the list once, tells the owner once and a late answer does not refill it`() {
        rig.up()
        rig.exchange("question", "answer")
        link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        assertEquals(emptyList<ConversationEntry>(), entries)
        link.status.value = LinkStatus(LinkState.REVOKED, started = true)
        link.answer("late 1")
        link.answer("late 2")
        rig.settle()
        assertEquals(emptyList<ConversationEntry>(), entries)
        assertEquals(listOf("answer"), rig.answers, "the owner was not told of a late answer")
        assertEquals(1, rig.revokedCalls.get())
        assertFalse(rig.controller.send("after", available = true, via = link))
    }

    @Test
    fun `an unmarked 403 is ACCESS_DENIED and wipes nothing`() {
        rig.up()
        rig.controller.send("question", available = true, via = link)
        link.status.value = LinkStatus(LinkState.ACCESS_DENIED)
        rig.await("denied") { rig.store.value.link.state == LinkState.ACCESS_DENIED }
        assertFalse(rig.controller.revoked)
        assertEquals("question", rig.store.value.held, "nothing is wiped")
        assertEquals(0, rig.revokedCalls.get())
    }

    @Test
    fun `a new link after a revocation is a new identity and lists again`() {
        rig.up()
        rig.exchange("old", "old")
        link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        val fresh = FakeConversationLink()
        rig.controller.attach(fresh)
        rig.await("mark cleared") { !rig.controller.revoked }
        fresh.status.value = LinkStatus(connected = true)
        rig.await("fresh link seen") { rig.store.value.link.connected }
        assertTrue(rig.controller.send("new", available = true, via = fresh))
        fresh.answer("hello again")
        rig.await("listed") { entries.lastOrNull() == ConversationEntry("hello again", false) }
        assertEquals(listOf(ConversationEntry("new", true), ConversationEntry("hello again", false)), entries)
    }

    @Test
    fun `the watcher hears the drop to Revoked after the list is cleared`() {
        rig.up()
        rig.exchange("question", "answer")
        link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("watcher told of the drop") { rig.changes.size == 2 }
        assertEquals(LinkChange(false, LinkState.REVOKED), rig.changes.last())
        assertEquals(emptyList<ConversationEntry>(), rig.listAtChange.last(), "told before the list was cleared")
    }

    @Test
    fun `a watcher that throws on Revoked still leaves the list cleared, the owner told and the collector alive`() {
        rig.up()
        rig.exchange("question", "answer")
        rig.onChange = { error("watcher failed") }
        link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("watcher called") { rig.changes.size == 2 }
        rig.await("revoked") { rig.controller.revoked }
        assertEquals(emptyList<ConversationEntry>(), entries)
        assertEquals(1, rig.revokedCalls.get())
        link.status.value = LinkStatus(LinkState.REVOKED, started = true)
        rig.await("the status collector still runs") { rig.store.value.link.started }
    }

    @Test
    fun `up and down are reported once each with the state of the link`() {
        rig.controller.attach(link)
        rig.settle()
        listOf(
            LinkStatus(connected = true, started = true),
            LinkStatus(connected = true, started = true, fault = null),
            LinkStatus(started = true, state = LinkState.NO_CONNECTION),
            LinkStatus(connected = true, started = true),
        ).forEach {
            link.status.value = it
            rig.settle()
        }
        assertEquals(
            listOf(
                LinkChange(true, LinkState.NO_CONNECTION),
                LinkChange(false, LinkState.NO_CONNECTION),
                LinkChange(true, LinkState.NO_CONNECTION),
            ),
            rig.changes,
        )
    }
}
