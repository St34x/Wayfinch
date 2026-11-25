// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** T1.245 QA: edges of the PROTO-A controller that the developer's tests leave open (limit, latch, order, thread). */
class ProtoEdgeTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    private fun ready() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.linkUp()
        rig.await("ui sees the link") { rig.controller.ui.value.link.connected }
    }

    private fun connectGlasses() {
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.await("ui sees the glasses") { rig.controller.ui.value.glasses == GlassesTextState.CONNECTED }
    }

    private fun kinds(): List<FakeGlassesText.Kind> = rig.fake.calls.map { it.kind }

    @Test
    fun `there is no length limit for one, two, three and four byte characters`() {
        ready()
        listOf("a" to 1, "\u00e9" to 2, "\u20ac" to 3, "\uD83D\uDE00" to 4).forEach { (char, bytes) ->
            val over = 2000 / bytes + 1
            assertTrue(rig.controller.canSend(char.repeat(over)), "$over x $bytes bytes is over the old 2000 cut")
            assertTrue(rig.controller.canSend(char.repeat(over * 100)), "${over * 100} x $bytes bytes")
        }
    }

    @Test
    fun `texts of 2001 and 10 000 bytes reach the link unchanged`() {
        ready()
        val edge = "\u20ac".repeat(666) + "abc"
        assertEquals(2001, edge.toByteArray(Charsets.UTF_8).size)
        assertTrue(rig.controller.send(edge))
        val long = "\u20ac".repeat(3333) + "a"
        assertEquals(10_000, long.toByteArray(Charsets.UTF_8).size)
        assertTrue(rig.controller.send(long))
        assertEquals(listOf(edge, long), rig.link.sent, "both texts left whole, not cut")
    }

    @Test
    fun `a send the link answers with null leaves no Sent mark and no held text`() {
        val silent = SilentLink(rig.link)
        val controller = ProtoController(silent, rig.glasses, ProtoDispatchers(rig.main, rig.main))
        controller.open()
        rig.linkUp()
        rig.await("ui sees the link") { controller.ui.value.link.connected }
        assertFalse(controller.send("question"))
        assertEquals(listOf("question"), rig.link.attempts)
        assertNull(controller.ui.value.held)
        assertNull(controller.ui.value.sentId)
        assertNull(controller.ui.value.refusal)
    }

    @Test
    fun `after Revoked a link that claims to be up again still sends nothing`() {
        ready()
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        rig.link.status.value = LinkStatus(connected = true)
        rig.await("ui sees the claim") { rig.controller.ui.value.link.connected }
        assertTrue(rig.controller.ui.value.revoked, "Revoked is final")
        assertFalse(rig.controller.canSend("hello"))
        assertFalse(rig.controller.send("hello"))
        assertEquals(emptyList<String>(), rig.link.attempts)
    }

    @Test
    fun `an unmarked 403 blocks sending only while it lasts and keeps the held text`() {
        ready()
        assertTrue(rig.controller.send("question"))
        rig.link.status.value = LinkStatus(LinkState.ACCESS_DENIED)
        rig.await("denied") { rig.controller.ui.value.link.state == LinkState.ACCESS_DENIED }
        assertFalse(rig.controller.canSend("again"))
        assertFalse(rig.controller.ui.value.revoked)
        assertEquals("question", rig.controller.ui.value.held, "nothing is wiped")
        rig.linkUp()
        rig.await("recovered") { rig.controller.ui.value.link.connected }
        assertTrue(rig.controller.send("again"), "a 403 is not a latch")
        assertEquals(listOf("question", "again"), rig.link.sent)
    }

    @Test
    fun `Revoked clears the held text, the Sent mark and a shown refusal, and a late refusal shows nothing`() {
        ready()
        rig.controller.send("question")
        rig.link.lanes.trySend(LaneRefusal("id1", "lane_forbidden"))
        rig.await("refusal shown") { rig.controller.ui.value.refusal == "lane_forbidden" }
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        rig.link.lanes.trySend(LaneRefusal("id1", "lane_unrouted"))
        rig.settle()
        val ui = rig.controller.ui.value
        assertNull(ui.held)
        assertNull(ui.sentId)
        assertNull(ui.refusal)
    }

    @Test
    fun `Revoked twice clears the glasses once and the link is never started again`() {
        ready()
        connectGlasses()
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("cleared") { FakeGlassesText.Kind.CLEAR in kinds() }
        rig.link.status.value = LinkStatus(LinkState.REVOKED, fault = LinkFault.PERSIST_FAILED)
        rig.await("fault seen") { rig.controller.ui.value.link.fault == LinkFault.PERSIST_FAILED }
        rig.settle()
        assertEquals(1, kinds().count { it == FakeGlassesText.Kind.CLEAR })
        assertEquals(1, rig.link.startThreads.size, "no start() after REVOKED: decision (b)")
    }

    @Test
    fun `Revoked while the glasses are connecting touches no page and a later connect shows no late answer`() {
        ready()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTING)
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.ui.value.revoked }
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.link.answer("late")
        rig.settle()
        assertEquals(listOf(FakeGlassesText.Kind.CONNECT), kinds(), "no clear, no showText on a page that was not up")
    }

    @Test
    fun `the clear of a revocation runs on the main thread`() {
        ready()
        connectGlasses()
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("cleared") { FakeGlassesText.Kind.CLEAR in kinds() }
        assertEquals(setOf(MAIN_THREAD), rig.adapters[0].threads.toSet())
    }

    @Test
    fun `an answer before Connect glasses builds no adapter and touches no glasses`() {
        ready()
        rig.link.answer("early")
        rig.await("answer shown on the phone") { rig.controller.ui.value.answer == "early" }
        rig.settle()
        assertEquals(emptyList<RecordingGlasses>(), rig.adapters.toList(), "an answer never starts the BLE side")
        assertEquals(emptyList<String>(), rig.events.toList())
    }

    @Test
    fun `answers with markup, links, controls and 3000 characters are drawn exactly as sent`() {
        ready()
        connectGlasses()
        val texts =
            listOf(
                "",
                "<a href=\"https://example.org\">x</a>",
                "[x](https://example.org) **b** &amp; %s %1\$s \${x}",
                "intent://scan/#Intent;scheme=zxing;end",
                "nul\u0000char and \u202e right-to-left override",
                "emoji \uD83D\uDE00 and lone \uD800 surrogate",
                "w".repeat(3000),
            )
        texts.forEach { rig.link.answer(it) }
        rig.await("all drawn") { rig.shown().size == texts.size }
        assertEquals(texts, rig.shown(), "in order, each once, unchanged")
        assertEquals(texts.last(), rig.controller.ui.value.answer)
    }

    @Test
    fun `Cancel again and again never leaves two live adapters and never connects by itself`() {
        rig.controller.connectGlasses()
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        repeat(3) { rig.controller.cancelGlasses() }
        rig.await("four adapters") { rig.adapters.size == 4 }
        rig.settle()
        var live = 0
        rig.events.forEach {
            if (it.startsWith("build:")) live++
            if (it.endsWith(":release")) live--
            assertTrue(live in 0..1, "two live adapters at '$it': ${rig.events}")
        }
        val connects = rig.adapters.map { a -> a.inner.calls.count { it.kind == FakeGlassesText.Kind.CONNECT } }
        assertEquals(listOf(2, 0, 0, 0), connects, "only the taps connect; a new adapter waits for the next tap")
    }

    @Test
    fun `Forget glasses without a connect only forgets and never connects`() {
        rig.controller.forgetGlasses()
        rig.await("forgotten") { rig.adapters.isNotEmpty() && rig.fake.calls.isNotEmpty() }
        rig.settle()
        assertEquals(listOf(FakeGlassesText.Kind.FORGET), kinds())
    }

    @Test
    fun `by default a reply that is not the open voice turn's own is listed and draws no text page`() {
        val controller = ProtoController(rig.link, rig.glasses, ProtoDispatchers(rig.main, rig.main))
        controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.linkUp()
        rig.await("ui sees the link") { controller.ui.value.link.connected }
        controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.await("ui sees the glasses") { controller.ui.value.glasses == GlassesTextState.CONNECTED }
        rig.link.answer("started by the agent")
        rig.await("listed") { controller.ui.value.answer == "started by the agent" }
        rig.settle()
        assertEquals(emptyList<String>(), rig.shown(), "the reply notification is its only way to the glasses")
    }

    @Test
    fun `a build without a link never sends, even if some link claims to be up`() {
        val dispatchers = ProtoDispatchers(rig.main, rig.main)
        val controller = ProtoController(rig.link, rig.glasses, dispatchers, available = false)
        controller.open()
        rig.linkUp()
        rig.await("ui sees the claim") { controller.ui.value.link.connected }
        assertFalse(controller.ui.value.available)
        assertFalse(controller.canSend("hello"))
        assertFalse(controller.send("hello"))
        assertEquals(emptyList<String>(), rig.link.attempts)
        // T1.339: no link from the owner (not enrolled, revoked, debuggable) is the no-link path; it sends nothing.
        val noLink = ProtoController({ null }, rig.glasses, dispatchers)
        noLink.open()
        rig.await("the owner gave no link") { !noLink.ui.value.available }
        assertFalse(noLink.canSend("hello"))
        assertFalse(noLink.send("hello"))
        assertNull(noLink.ui.value.sentId)
    }

    @Test
    fun `a hundred answers in a row are all drawn in order from the one collector`() {
        ready()
        connectGlasses()
        val texts = (1..100).map { "answer $it" }
        texts.forEach { rig.link.answer(it) }
        rig.await("all drawn") { rig.shown().size == texts.size }
        assertEquals(texts, rig.shown())
    }

    @Test
    fun `the default log keeps the newest lines and a snapshot does not follow later lines`() {
        val log = ProtoGlassesLog()
        repeat(ProtoGlassesLog.MAX_LINES + 50) { log.line("edge $it") }
        val snapshot = ProtoGlassesLog.recent()
        assertEquals("edge 50", snapshot.first(), "the oldest 50 were dropped first")
        log.line("edge next")
        assertEquals(ProtoGlassesLog.MAX_LINES, snapshot.size, "a snapshot is a copy")
        assertEquals("edge next", ProtoGlassesLog.recent().last())
    }

    @Test
    fun `four threads logging at once keep the buffer at its bound without an error`() {
        val log = ProtoGlassesLog()
        val failures = CopyOnWriteArrayList<Throwable>()
        val threads =
            (1..4).map { t ->
                Thread {
                    runCatching { repeat(500) { log.line("t$t line $it") } }.onFailure { failures += it }
                }
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(emptyList<Throwable>(), failures.toList())
        assertEquals(ProtoGlassesLog.MAX_LINES, ProtoGlassesLog.recent().size)
    }
}

/** A port that takes every text and answers "not sent" (the facade's null when no `welcome` is current). */
private class SilentLink(
    private val inner: FakeProtoLink,
) : ProtoLink by inner {
    override fun send(text: String): String? {
        inner.attempts += text
        return null
    }

    override fun sendTo(
        text: String,
        lane: String?,
    ): LinkSend = send(text)?.let { LinkSend.Sent(it) } ?: LinkSend.NotConnected
}
