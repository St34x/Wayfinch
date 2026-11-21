// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * Review T1.24e should-fixes: a later event of the same connection (OkHttp `onClosing` then `onFailure`) keeps the
 * `4409` hold, the re-enrol and the update state; a welcome up for 60 s re-arms the `4410` immediate reconnect; a
 * `4410` storm never gives two immediate reconnects in a row; a hook that feeds an event back cannot re-run the
 * sequence.
 */
class LinkStatesStickyTest {
    private fun strays(): List<LinkEvent> =
        listOf(LinkEvent.Lost, LinkEvent.Closed(1000), LinkEvent.Closed(4409), LinkEvent.Closed(4410), upgrade(403))

    @Test
    fun `4409 then a later event of the same connection keeps the 60 s hold`() {
        val events = listOf(LinkEvent.Lost, LinkEvent.Closed(1000), LinkEvent.Closed(4410), upgrade(403))
        (events + upgrade(503, retryAfter = "5")).forEach { later ->
            val f = StateFixture()
            f.states.on(LinkEvent.Closed(4409))
            f.advance(10)
            assertNotEquals(Next.ReconnectNow, f.states.on(later).next, "$later at +10 s: never immediate in the hold")
            assertFalse(f.states.mayConnect(), "$later at +10 s")
            f.advance(49)
            assertFalse(f.states.mayConnect(), "$later at +59 s")
            f.advance(1)
            assertTrue(f.states.mayConnect(), "$later at +60 s")
        }
    }

    @Test
    fun `4401 or 401 then a stray event stays re-enrol, and 4400 then a stray event stays update`() {
        val held =
            listOf(LinkEvent.Closed(4401), upgrade(401)).map { it to LinkDecision(null, Next.WaitForTap) } +
                (LinkEvent.Closed(4400) to LinkDecision(null, Next.Stop))
        held.forEach { (first, ignored) ->
            strays().forEach { stray ->
                val f = StateFixture()
                val state = f.states.on(first).state
                assertEquals(ignored, f.states.on(stray), "$first then $stray: ignored, never reconnect now")
                assertEquals(state, f.states.state, "$first then $stray")
                f.advance(HOUR)
                assertFalse(f.states.mayConnect(), "$first then $stray: no automatic attempt")
                assertTrue(f.nothingRan(), "$first then $stray")
            }
        }
    }

    @Test
    fun `a granted attempt then its result moves on, and a stray after that result is ignored again`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(4401))
        assertTrue(f.states.tryAgain())
        assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(LinkEvent.Lost))
        assertTrue(f.states.mayConnect(), "left re-enrol")
        f.states.on(LinkEvent.Closed(4401))
        assertTrue(f.states.tryAgain())
        assertEquals(LinkDecision(LinkState.REENROL, Next.WaitForTap), f.states.on(LinkEvent.Closed(4401)))
        assertEquals(LinkDecision(null, Next.WaitForTap), f.states.on(LinkEvent.Lost), "stray after the result")
        assertEquals(LinkState.REENROL, f.states.state)
    }

    @Test
    fun `a welcome ends re-enrol and update, and a revocation is taken in either state`() {
        listOf(LinkEvent.Closed(4401), LinkEvent.Closed(4400)).forEach { first ->
            val f = StateFixture()
            f.states.on(first)
            f.states.onConnected()
            assertEquals(LinkState.NO_CONNECTION, f.states.state, "$first then welcome")
            assertTrue(f.states.mayConnect(), "$first then welcome")
            val g = StateFixture()
            g.states.on(first)
            val revoked = LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true)
            assertEquals(revoked, g.states.on(upgrade(403, MARKED)), "$first then marked 403")
            assertEquals(1, g.sequence.runCount, "$first then marked 403")
        }
    }

    @Test
    fun `4410, connected, 4410 reconnects at once both times`() {
        val f = StateFixture()
        assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(4410)).next)
        f.states.onConnected()
        f.advance(WEEK)
        assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(4410)).next, "a week later")
        assertEquals(Next.Backoff(), f.states.on(LinkEvent.Closed(4410)).next, "no welcome in between")
        assertTrue(f.nothingRan())
    }

    @Test
    fun `a 4410 storm never gives two immediate reconnects in a row`() {
        val f = StateFixture()
        val nexts = List(STORM) { f.states.on(LinkEvent.Closed(4410)).next }
        assertTrue(nexts.zipWithNext().none { (a, b) -> a == Next.ReconnectNow && b == Next.ReconnectNow })
        assertTrue(nexts.all { it == Next.ReconnectNow || it == Next.Backoff() }, "only immediate or backoff")
        assertTrue(nexts.count { it == Next.ReconnectNow } <= STORM / 2, "at most every other attempt")
        assertTrue(f.states.mayConnect())
        assertTrue(f.nothingRan())
    }

    @Test
    fun `a hook that feeds an event back does not re-run the sequence`() {
        val flag = MemoryFlag()
        val sequence = RevocationSequence(flag, RevocationLog { })
        val states = LinkStates(sequence) { Instant.EPOCH }
        val fedBack = mutableListOf<LinkDecision>()
        sequence.register(RevocationStep.PERSIST_FLAG) { flag.set("a".repeat(64)) }
        sequence.register(RevocationStep.WIPE_SECRETS) { fedBack += states.on(LinkEvent.Closed(4403)) }
        assertEquals(LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true), states.on(LinkEvent.Closed(4403)))
        assertEquals(1, sequence.runCount)
        assertEquals(listOf(LinkDecision(LinkState.REVOKED, Next.Stop)), fedBack)
        assertEquals(LinkState.REVOKED, states.state)
    }
}

private const val HOUR = 3600L
private const val WEEK = 7 * 24 * 3600L
private const val STORM = 10_000
