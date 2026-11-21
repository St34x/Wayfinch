// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.WebSocket
import okio.ByteString.Companion.encodeUtf8
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/** T1.24b edges over the TLS MockWebServer and OkHttp's own threads: replay with the floor, bad frames, close order. */
class LinkSessionWireEdgeTest {
    private val wire = WireFixture()

    @AfterEach
    fun stop() = wire.shutdown()

    private fun hellos() = wire.received.filter { "\"type\":\"hello\"" in it }

    private fun noMoreDecisions() {
        assertNull(wire.decisions.poll(QUIET_SECONDS, TimeUnit.SECONDS), "a second decision")
    }

    private fun onHello(react: (WebSocket) -> Unit) =
        WireFixture.Script(onText = { socket, text -> if ("\"type\":\"hello\"" in text) react(socket) })

    @Test
    fun `a replay after a reconnect carries the delivered floor in the hello and delivers each frame once`() {
        wire.start()
        val firstFrames = arrayOf(Frames.welcome(1), Frames.msgOut(1), Frames.msgOut(2), Frames.msgOut(3))
        wire.serve(
            onHello { socket ->
                firstFrames.forEach { socket.send(it) }
                socket.close(GOING_AWAY, null)
            },
        )
        wire.serve(wire.answerHello(Frames.welcome(2), Frames.msgOut(2), Frames.msgOut(3), Frames.msgOut(4)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(1L, 2L, 3L), wire.delivered().map { it.seq })
        wire.decision()
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(4L), wire.delivered().map { it.seq })
        assertTrue("\"lastAckedSeq\":0" in hellos()[0] && "\"lastAckedSeq\":3" in hellos()[1], hellos().toString())
        assertEquals(listOf(4L), wire.acks(), "the first connection ended before its ack was due")
    }

    @Test
    fun `a second welcome ends the connection with one Lost and no second welcome event`() {
        wire.start()
        wire.serve(wire.answerHello(Frames.welcome(1), Frames.welcome(1), Frames.msgOut(1)))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(LinkState.NO_CONNECTION, wire.decision().state)
        noMoreDecisions()
        assertEquals(1, wire.welcomes.size)
        assertTrue("link: ended second_welcome" in wire.log)
        assertEquals(emptyList<Long?>(), wire.delivered().map { it.seq })
    }

    @Test
    fun `a binary frame ends the connection with one Lost, the cancel's own failure adds nothing`() {
        wire.start()
        wire.serve(onHello { it.send("raw".encodeUtf8()) })
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(LinkState.NO_CONNECTION, wire.decision().state)
        noMoreDecisions()
        assertTrue("link: ended binary_frame" in wire.log, wire.log.toString())
        assertEquals(emptyList<Long>(), wire.acks())
    }

    @Test
    fun `a frame of exactly maxFrame bytes is delivered over the wire`() {
        wire.start()
        val max = Frames.msgOut(1, "").length + FILL
        wire.serve(wire.answerHello(Frames.welcome(1, max.toLong()), Frames.msgOut(1, "x".repeat(FILL))))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(listOf(1L), wire.delivered().map { it.seq })
        assertTrue(wire.decisions.isEmpty())
    }

    @Test
    fun `a frame of maxFrame plus one byte ends the connection over the wire and is not delivered`() {
        wire.start()
        val max = Frames.msgOut(1, "").length + FILL
        wire.serve(wire.answerHello(Frames.welcome(1, max.toLong()), Frames.msgOut(1, "x".repeat(FILL + 1))))
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(LinkState.NO_CONNECTION, wire.decision().state)
        assertTrue("link: ended over_max_frame" in wire.log, wire.log.toString())
        assertEquals(emptyList<Long?>(), wire.delivered().map { it.seq })
    }

    @Test
    fun `a welcome and then close 4401 on OkHttp's threads leaves re-enrol`() {
        wire.start()
        wire.serve(
            onHello {
                it.send(Frames.welcome(1))
                it.close(UNAUTHORIZED, null)
            },
        )
        assertTrue(wire.session.open(wire.plan()))
        assertEquals(LinkState.REENROL, wire.decision().state)
        assertEquals(LinkState.REENROL, wire.state.states.state)
        assertEquals(1, wire.welcomes.size)
    }

    private companion object {
        const val FILL = 200
        const val QUIET_SECONDS = 1L
        const val UNAUTHORIZED = 4401
        const val GOING_AWAY = 1001
    }
}
