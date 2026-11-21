// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.Next
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.24b fix round, review S1: a frame before the `welcome` (the server's `error` `unsupported_version` answers a
 * bad `hello`) is decoded but never delivered, acked or answered; the phone reads no more, closes `1002` and lets the
 * first close callback decide, so the server's `4400` still reaches the states (`UPDATE_APP`, stop).
 */
class LinkSessionPreWelcomeTest {
    private fun SessionRig.nothingDelivered(): Boolean =
        runBlocking { withTimeoutOrNull(QUIET_MILLIS) { session.incoming.first() } } == null

    @Test
    fun `S1 an error and then close 4400 before the welcome give update-app and stop, nothing delivered or acked`() {
        val rig = SessionRig(ackDelayMillis = 1)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.error())
        rig.closing(UNSUPPORTED_VERSION)
        assertEquals(1, rig.decisions.size)
        assertEquals(LinkState.UPDATE_APP, rig.decisions[0].state)
        assertEquals(Next.Stop, rig.decisions[0].next)
        assertEquals(LinkState.UPDATE_APP, rig.fx.states.state)
        assertEquals(PROTOCOL_ERROR, rig.socket.closes.first())
        assertEquals(listOf("hello"), rig.socket.types(), "no ack, no pong")
        assertTrue(rig.nothingDelivered())
        assertEquals(listOf("link: upgrade 101", "link: refused not_welcomed", "link: closed 4400"), rig.log.toList())
    }

    @Test
    fun `S1 two msg_out before the welcome and then close 1000 - nothing delivered, one close 1002, one decision`() {
        val rig = SessionRig(ackDelayMillis = 1)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.msgOut(1), Frames.msgOut(2), Frames.welcome(1), Frames.msgOut(1))
        rig.closing(NORMAL)
        rig.closed(NORMAL)
        assertEquals(1, rig.socket.closes.count { it == PROTOCOL_ERROR })
        assertEquals(1, rig.decisions.size)
        assertFalse(rig.socket.cancelled)
        assertEquals(0L, rig.floor.seq)
        assertEquals(emptyList<Any>(), rig.welcomes.toList())
        assertEquals(listOf("hello"), rig.socket.types())
        assertTrue(rig.nothingDelivered())
    }

    @Test
    fun `S1 a frame before the welcome and no close - one Lost at the welcome deadline, the socket cancelled`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.msgOut(1))
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        val end = System.nanoTime() + WAIT_NANOS
        while (rig.decisions.isEmpty() && System.nanoTime() < end) Thread.sleep(POLL_MILLIS)
        assertEquals(listOf(LinkState.NO_CONNECTION), rig.decisions.map { it.state })
        assertTrue(rig.socket.cancelled)
        assertTrue("link: ended welcome_timeout" in rig.log, rig.log.toString())
        Thread.sleep(DEADLINE_MILLIS)
        assertEquals(1, rig.decisions.size)
        assertTrue(rig.open())
    }

    @Test
    fun `S1 over the wire - the server's error and 4400 before any welcome give update-app and stop`() {
        val wire = WireFixture()
        wire.start()
        try {
            wire.serve(
                WireFixture.Script(onText = { socket, text ->
                    if ("\"type\":\"hello\"" in text) {
                        socket.send(Frames.error())
                        socket.close(UNSUPPORTED_VERSION, null)
                    }
                }),
            )
            assertTrue(wire.session.open(wire.plan()))
            val decision = wire.decision()
            assertEquals(LinkState.UPDATE_APP, decision.state)
            assertEquals(Next.Stop, decision.next)
            assertEquals(emptyList<Any>(), wire.delivered())
            assertEquals(emptyList<Long>(), wire.acks())
            assertTrue("link: refused not_welcomed" in wire.log, wire.log.toString())
        } finally {
            wire.shutdown()
        }
    }

    private companion object {
        const val UNSUPPORTED_VERSION = 4400
        const val PROTOCOL_ERROR = 1002
        const val NORMAL = 1000
        const val QUIET_MILLIS = 200L
        const val DEADLINE_MILLIS = 300L
        const val POLL_MILLIS = 10L
        const val WAIT_NANOS = 3_000_000_000L
    }
}
