// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.Next
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Edges of the `welcome` deadline (security F3) and of close `4400` (review S1): what stops the deadline, what must not
 * start it, and that `4400` means "update the app" with or without an `error` frame before it.
 */
class LinkSessionDeadlineEdgeTest {
    private fun SessionRig.noDeadlineLeft() = Thread.sleep(DEADLINE_MILLIS * 2).also { check(connections > 0) }

    private fun SessionRig.firstDelivered() =
        runBlocking { withTimeoutOrNull(WAIT_MILLIS) { session.incoming.first() } }

    @Test
    fun `a frame after the welcome and past the deadline is delivered and acked, the deadline did not fire`() {
        val rig = SessionRig(ackDelayMillis = 1, welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        rig.noDeadlineLeft()
        rig.text(Frames.msgOut(1))
        assertEquals(1L, rig.firstDelivered()?.seq)
        assertEquals(listOf(1L), rig.acksWhen { it.isNotEmpty() })
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        assertFalse(rig.socket.cancelled)
        assertFalse(rig.log.any { "welcome_timeout" in it }, rig.log.toString())
    }

    @Test
    fun `a close before the welcome stops the deadline - one decision, no cancel by the phone, no second Lost`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.closing(NORMAL)
        rig.noDeadlineLeft()
        assertEquals(1, rig.decisions.size)
        assertFalse(rig.socket.cancelled)
        assertFalse(rig.log.any { "welcome_timeout" in it }, rig.log.toString())
    }

    @Test
    fun `a failure before the welcome stops the deadline too`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.failed()
        rig.noDeadlineLeft()
        assertEquals(1, rig.decisions.size)
        assertFalse(rig.log.any { "welcome_timeout" in it }, rig.log.toString())
    }

    @Test
    fun `the deadline starts at the upgrade, not at open - a socket still in its handshake is not cut`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.noDeadlineLeft()
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        assertFalse(rig.socket.cancelled)
    }

    @Test
    fun `an old connection's deadline does not end the next connection that got its welcome`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.closing(NORMAL)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        rig.noDeadlineLeft()
        assertEquals(1, rig.decisions.size, "only the first connection ended")
        assertFalse(rig.socket.cancelled)
        assertEquals(1, rig.welcomes.size)
    }

    @Test
    fun `close 4400 after a welcome with no error frame is update-app and stop`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        rig.closing(UNSUPPORTED_VERSION)
        assertEquals(LinkState.UPDATE_APP, rig.fx.states.state)
        assertEquals(Next.Stop, rig.decisions.single().next)
        assertFalse(rig.open())
    }

    @Test
    fun `close 4400 right after the upgrade with no frame at all is update-app and stop`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.closing(UNSUPPORTED_VERSION)
        assertEquals(LinkState.UPDATE_APP, rig.fx.states.state)
        assertEquals(Next.Stop, rig.decisions.single().next)
        assertEquals(listOf("link: upgrade 101", "link: closed 4400"), rig.log.toList())
        assertFalse(rig.open())
    }

    @Test
    fun `close 4400 after a refused msg_out (not an error frame) is update-app and stop too`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.msgOut(1))
        rig.closing(UNSUPPORTED_VERSION)
        assertEquals(LinkState.UPDATE_APP, rig.fx.states.state)
        assertEquals(Next.Stop, rig.decisions.single().next)
    }

    @Test
    fun `a failure after a refused frame is the one Lost, and a binary frame after it adds nothing`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.error())
        rig.binary()
        assertEquals(emptyList<Any>(), rig.decisions.toList(), "a binary frame ended a refused connection")
        assertFalse(rig.socket.cancelled)
        assertEquals(listOf(PROTOCOL_ERROR), rig.socket.closes.toList())
        rig.failed()
        val decision = rig.decisions.single()
        assertEquals(LinkState.NO_CONNECTION, decision.state)
        assertNotNull(decision.next as? Next.Backoff)
    }

    @Test
    fun `over the wire - a server that upgrades and closes 4400 with no frame gives update-app and stop`() {
        val wire = WireFixture()
        wire.start()
        try {
            wire.serve(WireFixture.Script(opened = { it.close(UNSUPPORTED_VERSION, null) }))
            assertTrue(wire.session.open(wire.plan()))
            val decision = wire.decision()
            assertEquals(LinkState.UPDATE_APP, decision.state)
            assertEquals(Next.Stop, decision.next)
            assertEquals(emptyList<Any>(), wire.welcomes.toList())
        } finally {
            wire.shutdown()
        }
    }

    private companion object {
        const val DEADLINE_MILLIS = 300L
        const val WAIT_MILLIS = 3_000L
        const val NORMAL = 1000
        const val PROTOCOL_ERROR = 1002
        const val UNSUPPORTED_VERSION = 4400
    }
}
