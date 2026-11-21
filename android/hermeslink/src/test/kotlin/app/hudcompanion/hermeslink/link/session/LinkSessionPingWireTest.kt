// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Security F3: the 25 s WebSocket ping must be on the socket a real [LinkSession] opens (the client of the planner's
 * plan, through the session's default `SessionIo`), not only on a client built by the factory in a test.
 */
class LinkSessionPingWireTest {
    private fun field(
        owner: Class<*>,
        name: String,
    ) = owner.getDeclaredField(name).apply { isAccessible = true }

    @Test
    fun `the socket a real session opens pings every 25 seconds`() {
        val wire = WireFixture()
        wire.start()
        try {
            wire.serve(wire.answerHello(Frames.welcome(1)))
            assertTrue(wire.session.open(wire.plan()))
            val end = System.nanoTime() + WAIT_NANOS
            while (wire.welcomes.isEmpty() && System.nanoTime() < end) Thread.sleep(POLL_MILLIS)
            assertEquals(1, wire.welcomes.size, "no welcome")
            val live = checkNotNull(field(LinkSession::class.java, "live").get(wire.session) as LinkConnection?)
            val socket = field(ConnectionOut::class.java, "socket").get(live.out)
            assertTrue(socket.javaClass.name.endsWith("RealWebSocket"), socket.javaClass.name)
            assertEquals(PING_MILLIS, field(socket.javaClass, "pingIntervalMillis").getLong(socket))
        } finally {
            wire.shutdown()
        }
    }

    private companion object {
        const val PING_MILLIS = 25_000L
        const val WAIT_NANOS = 5_000_000_000L
        const val POLL_MILLIS = 10L
    }
}
