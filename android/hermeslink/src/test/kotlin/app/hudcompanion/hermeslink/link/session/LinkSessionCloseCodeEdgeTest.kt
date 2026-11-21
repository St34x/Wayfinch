// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.Next
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.24b/T1.24e edges: close codes reach `LinkStates` once per connection, in callback order, whatever OkHttp does. */
class LinkSessionCloseCodeEdgeTest {
    private val orders =
        listOf(
            listOf("closing", "closed", "failure"),
            listOf("closed", "failure", "closing"),
            listOf("failure", "closing", "closed"),
        )

    private fun SessionRig.report(
        kind: String,
        code: Int,
    ) = when (kind) {
        "closing" -> closing(code)
        "closed" -> closed(code)
        else -> failed()
    }

    @Test
    fun `every close code reaches the states once per connection whatever order OkHttp reports it in`() {
        for (code in CODES) {
            for (order in orders) {
                val rig = SessionRig()
                assertTrue(rig.open())
                rig.upgrade()
                rig.text(Frames.welcome(1))
                order.forEach { rig.report(it, code) }
                assertEquals(1, rig.decisions.size, "code $code, order $order")
                val codeSeen = order.first() != "failure" // the first callback is the connection's one event
                val revokes = if (code == REVOKE && codeSeen) 1 else 0
                assertEquals(revokes, rig.fx.sequence.runCount, "revocation runs for $code, order $order")
            }
        }
    }

    @Test
    fun `a close code decides the next automatic attempt and the state`() {
        val table =
            mapOf(
                1001 to (LinkState.NO_CONNECTION to true),
                1008 to (LinkState.NO_CONNECTION to true),
                1009 to (LinkState.NO_CONNECTION to true),
                4410 to (LinkState.NO_CONNECTION to true),
                4400 to (LinkState.UPDATE_APP to false),
                4401 to (LinkState.REENROL to false),
                4403 to (LinkState.REVOKED to false),
                4409 to (LinkState.CONNECTED_ELSEWHERE to false),
            )
        table.forEach { (code, expected) ->
            val rig = SessionRig()
            assertTrue(rig.open())
            rig.closing(code)
            assertEquals(expected.first, rig.fx.states.state, "state after $code")
            assertEquals(expected.second, rig.open(), "automatic attempt after $code")
            assertEquals(if (expected.second) 2 else 1, rig.connections, "sockets after $code")
        }
    }

    @Test
    fun `4409 holds the automatic attempt for 60 seconds, then it may open again`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.closing(CONNECTED_ELSEWHERE)
        rig.fx.advance(HOLD_SECONDS - 1)
        assertFalse(rig.open())
        rig.fx.advance(2)
        assertTrue(rig.open())
    }

    @Test
    fun `a welcome and then the same connection's close 4401 leaves re-enrol, not no-connection`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        assertEquals(1, rig.welcomes.size)
        rig.closing(UNAUTHORIZED)
        assertEquals(LinkState.REENROL, rig.fx.states.state)
        assertFalse(rig.open())
    }

    @Test
    fun `a granted attempt that gets its welcome ends re-enrol`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.closing(UNAUTHORIZED)
        assertTrue(rig.openAfterTap())
        rig.upgrade()
        assertEquals(LinkState.REENROL, rig.fx.states.state, "the 101 alone ends nothing")
        rig.text(Frames.welcome(1))
        assertEquals(LinkState.NO_CONNECTION, rig.fx.states.state)
        assertEquals(1, rig.decisions.size, "the welcome is not a decision")
    }

    @Test
    fun `a failure or close after the phone ended the connection adds no second decision`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.binary()
        assertTrue(rig.socket.cancelled)
        rig.failed("Canceled")
        rig.closed(ABNORMAL)
        rig.closing(UNAUTHORIZED)
        assertEquals(1, rig.decisions.size)
        assertEquals(Next.Backoff(), rig.decisions[0].next)
        assertEquals(LinkState.NO_CONNECTION, rig.fx.states.state)
        assertEquals(listOf("link: upgrade 101", "link: ended binary_frame"), rig.log.toList())
    }

    @Test
    fun `a ping before the welcome is refused unanswered, the phone closes 1002 and the server's close decides`() {
        val rig = SessionRig()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.ping(), Frames.welcome(1))
        assertEquals(listOf("hello"), rig.socket.types())
        assertEquals(listOf(PROTOCOL_ERROR), rig.socket.closes.toList())
        assertFalse(rig.socket.cancelled)
        assertEquals(emptyList<Any>(), rig.welcomes.toList())
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        rig.closing(PROTOCOL_ERROR)
        assertEquals(1, rig.decisions.size)
    }

    @Test
    fun `nit 9 - the phone's end cancels the old socket before the owner hears, so a reopen leaves one socket open`() {
        val rig = SessionRig()
        val openAtReport = mutableListOf<Int>()
        rig.whenDecided = {
            assertTrue(rig.open())
            openAtReport += rig.sockets.count { !it.cancelled }
        }
        assertTrue(rig.open())
        rig.upgrade()
        rig.binary()
        assertEquals(listOf(1), openAtReport, "uncancelled sockets after the owner reopened from decided")
        assertEquals(2, rig.connections)
    }

    @Test
    fun `close ends the live connection once and its closing reply is the one decision`() {
        val rig = SessionRig()
        rig.session.close()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        rig.session.close()
        assertEquals(listOf(NORMAL), rig.socket.closes.toList())
        assertTrue(rig.decisions.isEmpty())
        rig.closing(NORMAL)
        rig.closed(NORMAL)
        assertEquals(1, rig.decisions.size)
        assertTrue(rig.open(), "the session may open again after its own close")
    }

    private companion object {
        val CODES = listOf(1000, 1001, 1008, 1009, 4400, 4401, 4403, 4409, 4410)
        const val REVOKE = 4403
        const val UNAUTHORIZED = 4401
        const val CONNECTED_ELSEWHERE = 4409
        const val ABNORMAL = 1006
        const val NORMAL = 1000
        const val PROTOCOL_ERROR = 1002
        const val HOLD_SECONDS = 60L
    }
}
