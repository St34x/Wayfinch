// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.Next
import okhttp3.WebSocket
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** T1.24b over the T1.24a TLS MockWebServer: the welcome without `seq`, SAT-PL-60 replays, the T1.24e carries. */
class LinkSessionWireTest {
    private val wire = WireFixture(floor = 5)

    @AfterEach
    fun stop() = wire.shutdown()

    private fun seqs() = wire.delivered().map { it.seq }

    @Test
    fun `welcome without seq - the welcome and frames 6 and 7 are processed, the only ack is 7`() {
        wire.start()
        wire.serve(wire.answerHello(Frames.welcome(6), Frames.msgOut(6), Frames.msgOut(7)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(6L, 7L), seqs())
        assertEquals(listOf(7L), wire.acks())
        assertEquals(listOf(6L), wire.welcomes.map { it.resumeFrom })
        assertTrue("\"lastAckedSeq\":5" in wire.received.first(), "hello")
    }

    @Test
    fun `welcome without seq - resumeFrom past lastAckedSeq plus one is read without error`() {
        wire.start()
        wire.serve(wire.answerHello(Frames.welcome(9), Frames.msgOut(9), Frames.msgOut(10)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(9L, 10L), seqs())
        assertEquals(listOf(10L), wire.acks())
        assertEquals(listOf(9L), wire.welcomes.map { it.resumeFrom })
    }

    @Test
    fun `SAT-PL-60 a replay delivers each frame once and sends one ack, never one for the welcome`() {
        wire.start()
        val replay = arrayOf(Frames.welcome(4), Frames.msgOut(4), Frames.msgOut(5), Frames.msgOut(6))
        wire.serve(wire.answerHello(*replay, Frames.msgOut(7)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(6L, 7L), seqs())
        assertEquals(listOf(7L), wire.acks())
    }

    @Test
    fun `SAT-PL-60 a frame before the welcome ends the session without processing`() {
        wire.start()
        wire.serve(wire.answerHello(Frames.ping(), Frames.msgOut(6), Frames.welcome(6), Frames.msgOut(7)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(LinkState.NO_CONNECTION, wire.decision().state)
        assertEquals(emptyList<Long?>(), seqs())
        assertEquals(emptyList<Long>(), wire.acks())
        assertEquals(1, wire.received.size, "the phone answered a frame before the welcome")
        assertEquals(emptyList<Any>(), wire.welcomes)
    }

    @Test
    fun `T1-24e carry - onOpen then 4410 without a welcome gives Backoff on the second round`() {
        wire.start()
        repeat(2) { wire.serve(WireFixture.Script(opened = { it.close(CERT_SUPERSEDED, null) })) }
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.ReconnectNow, wire.decision().next)
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.Backoff(), wire.decision().next)
    }

    @Test
    fun `T1-24g carry - a welcome before each 4410 does not re-arm the immediate reconnect within 60 s`() {
        wire.start()
        val welcomeThenClose =
            WireFixture.Script(onText = { socket, _ ->
                socket.send(Frames.welcome(6))
                socket.close(CERT_SUPERSEDED, null)
            })
        repeat(2) { wire.serve(welcomeThenClose) }
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.ReconnectNow, wire.decision().next)
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.Backoff(), wire.decision().next, "welcome then 4410 on every connection cannot loop")
        assertEquals(2, wire.welcomes.size)
    }

    /**
     * Round 1 closes `4410` before any `welcome` (`ReconnectNow`); round 2 sends the `welcome`, the states' clock moves
     * [upSeconds] once the phone has taken it, then the server closes `4410`: the decision of that close.
     */
    private fun secondCloseAfter(upSeconds: Long): Next {
        wire.start()
        val serverSide = CompletableFuture<WebSocket>()
        wire.serve(WireFixture.Script(opened = { it.close(CERT_SUPERSEDED, null) }))
        wire.serve(
            WireFixture.Script(onText = { socket, text ->
                if ("\"type\":\"hello\"" in text) socket.send(Frames.welcome(6)).also { serverSide.complete(socket) }
            }),
        )
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.ReconnectNow, wire.decision().next)
        assertTrue(wire.session.open(wire.plan()))
        val socket = serverSide.get(WAIT_SECONDS, TimeUnit.SECONDS)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (wire.welcomes.isEmpty() && System.nanoTime() < end) Thread.sleep(POLL_MILLIS)
        assertEquals(1, wire.welcomes.size, "the phone took the welcome")
        synchronized(wire.state.states) { wire.state.advance(upSeconds) }
        socket.close(CERT_SUPERSEDED, null)
        return wire.decision().next
    }

    @Test
    fun `wire positive control - a welcome up 60 s before a second 4410 re-arms the immediate reconnect`() {
        assertEquals(Next.ReconnectNow, secondCloseAfter(60))
    }

    @Test
    fun `wire positive control - a welcome up 59 s before a second 4410 gives Backoff`() {
        assertEquals(Next.Backoff(), secondCloseAfter(59))
    }

    @Test
    fun `SF2 the owner's decided carries the event - Closed(4410) for a 4410 close, Refused for a 503 upgrade`() {
        wire.start()
        wire.serve(WireFixture.Script(opened = { it.close(CERT_SUPERSEDED, null) }))
        wire.tls.server.enqueue(MockResponse().setResponseCode(UNAVAILABLE).addHeader("Retry-After", "7"))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.ReconnectNow, wire.decision().next)
        assertEquals(LinkEvent.Closed(CERT_SUPERSEDED), wire.endings.poll())
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(Next.Backoff(atLeast = Duration.ofSeconds(7)), wire.decision().next)
        val refused = wire.endings.poll()
        assertTrue(refused is LinkEvent.Refused, "$refused")
        assertEquals(UNAVAILABLE, (refused as LinkEvent.Refused).status)
        assertEquals(Duration.ofSeconds(7), refused.retryAfter)
    }

    private companion object {
        const val CERT_SUPERSEDED = 4410
        const val UNAVAILABLE = 503
        const val WAIT_SECONDS = 5L
        const val POLL_MILLIS = 10L
    }
}
