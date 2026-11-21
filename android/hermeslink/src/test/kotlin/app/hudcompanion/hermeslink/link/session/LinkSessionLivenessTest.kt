// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * T1.24b fix round: the `welcome` deadline (security F3), the session timer's thread ends when idle (review S4), and
 * an open that throws leaves no live connection behind (QA F5).
 */
class LinkSessionLivenessTest {
    private fun timerThreads(): Int = Thread.getAllStackTraces().keys.count { it.name == "link-timer" && it.isAlive }

    @Test
    fun `F3 a server that upgrades and sends nothing gives one Lost at the welcome deadline, then open works again`() {
        val wire = WireFixture(welcomeTimeout = Duration.ofMillis(DEADLINE_MILLIS))
        wire.start()
        try {
            wire.serve(WireFixture.Script())
            assertTrue(wire.session.open(wire.plan()))
            assertEquals(LinkState.NO_CONNECTION, wire.decision().state)
            assertNull(wire.decisions.poll(DEADLINE_MILLIS * 2, TimeUnit.MILLISECONDS), "a second decision")
            assertTrue("link: ended welcome_timeout" in wire.log, wire.log.toString())
            wire.serve(wire.answerHello(Frames.welcome(1)))
            assertTrue(wire.session.open(wire.plan()), "live was not cleared")
            assertNull(wire.decisions.poll(DEADLINE_MILLIS * 2, TimeUnit.MILLISECONDS), "the welcome did not stop it")
            assertEquals(1, wire.welcomes.size)
        } finally {
            wire.shutdown()
        }
    }

    @Test
    fun `F3 control - a welcome in time cancels the deadline`() {
        val rig = SessionRig(welcomeMillis = DEADLINE_MILLIS)
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
        Thread.sleep(DEADLINE_MILLIS * 2)
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        assertFalse(rig.socket.cancelled)
    }

    @Test
    fun `S4 the link-timer threads of 50 dropped sessions that each acked once are gone after 3 seconds`() {
        val before = timerThreads()
        repeat(SESSIONS) {
            val rig = SessionRig(ackDelayMillis = 1)
            assertTrue(rig.open())
            rig.upgrade()
            rig.text(Frames.welcome(1), Frames.msgOut(1))
            assertEquals(listOf(1L), rig.acksWhen { it.isNotEmpty() })
        }
        assertTrue(timerThreads() > 0, "positive control: no link-timer thread ran")
        val end = System.nanoTime() + Duration.ofSeconds(IDLE_SECONDS).toNanos()
        while (timerThreads() > before && System.nanoTime() < end) Thread.sleep(POLL_MILLIS)
        assertTrue(timerThreads() <= before, "link-timer threads: ${timerThreads()}, before: $before")
    }

    @Test
    fun `QA F5 an open that throws reaches the caller and the next open starts a connection`() {
        val rig = SessionRig()
        rig.failNextOpen = true
        assertThrows<IllegalStateException> { rig.open() }
        assertTrue(rig.open())
        assertEquals(1, rig.connections)
    }

    private companion object {
        const val DEADLINE_MILLIS = 300L
        const val SESSIONS = 50
        const val IDLE_SECONDS = 3L
        const val POLL_MILLIS = 100L
    }
}
