// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * T1.24e gate round 2 carries (T1.24g): no `ReconnectNow` inside a hold (QA F1), `welcome` then `4410` on every
 * connection cannot loop (security should-fix 1), and the held-state `4410` row after a granted tap (review nit 2).
 */
class LinkStatesCarryTest {
    private fun StateFixture.superseded(): Next = states.on(LinkEvent.Closed(CERT_SUPERSEDED)).next

    private fun StateFixture.supersededAfter(upSeconds: Long): Next {
        states.onConnected()
        advance(upSeconds)
        return superseded()
    }

    @Test
    fun `QA F1 a 4410 one second after 4409 backs off for the rest of the hold, and at +60 s it is immediate again`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(REPLACED))
        f.advance(1)
        assertEquals(Next.Backoff(atLeast = Duration.ofSeconds(59)), f.superseded())
        assertFalse(f.states.mayConnect(), "next and mayConnect agree")
        f.advance(59)
        assertTrue(f.states.mayConnect())
        assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(CERT_SUPERSEDED)).next, "at +60 s")
        assertTrue(f.nothingRan())
    }

    @Test
    fun `a 4410 under a Retry-After floor backs off for the rest of the floor`() {
        val f = StateFixture()
        f.states.on(upgrade(429, retryAfter = "120"))
        f.advance(20)
        assertEquals(Next.Backoff(atLeast = Duration.ofSeconds(100)), f.superseded())
        assertFalse(f.states.mayConnect())
    }

    @Test
    fun `100 rounds of welcome, 1 s, 4410 never give two immediate reconnects in a row and at most 50`() {
        val f = StateFixture()
        val nexts = List(ROUNDS) { f.supersededAfter(1) }
        assertTrue(nexts.zipWithNext().none { (a, b) -> a == Next.ReconnectNow && b == Next.ReconnectNow }, "$nexts")
        assertTrue(nexts.count { it == Next.ReconnectNow } <= ROUNDS / 2, "${nexts.count { it == Next.ReconnectNow }}")
        assertTrue(nexts.all { it == Next.ReconnectNow || it == Next.Backoff() }, "only immediate or backoff")
        assertTrue(f.nothingRan())
    }

    @Test
    fun `60 s up before each 4410 - each is immediate, 59 s up - the second in a row backs off`() {
        val f = StateFixture()
        assertEquals(List(ROUNDS) { Next.ReconnectNow }, List(ROUNDS) { f.supersededAfter(REARM_SECONDS) })
        val g = StateFixture()
        assertEquals(Next.ReconnectNow, g.supersededAfter(REARM_SECONDS - 1))
        assertEquals(Next.Backoff(), g.supersededAfter(REARM_SECONDS - 1), "59 s up after an immediate reconnect")
        assertEquals(Next.ReconnectNow, g.supersededAfter(REARM_SECONDS - 1), "after a backoff: immediate again")
    }

    @Test
    fun `review nit 2 - 4401, a granted try again, then 4410 waits for the tap again`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(UNAUTHORIZED))
        assertTrue(f.states.tryAgain())
        assertEquals(LinkDecision(null, Next.WaitForTap), f.states.on(LinkEvent.Closed(CERT_SUPERSEDED)))
        assertEquals(LinkState.REENROL, f.states.state)
        assertFalse(f.states.mayConnect())
        assertTrue(f.states.tryAgain(), "one more tap is granted")
        assertTrue(f.nothingRan())
    }
}

private const val CERT_SUPERSEDED = 4410
private const val REPLACED = 4409
private const val UNAUTHORIZED = 4401
private const val REARM_SECONDS = 60L
private const val ROUNDS = 100
