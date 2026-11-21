// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.Next
import app.hudcompanion.hermeslink.link.state.StateFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * The reconnect policy as T1.24h will drive it (T1.24g QA): [app.hudcompanion.hermeslink.link.state.LinkStates] says
 * what to do with a close, [ReconnectBackoff] says how long to wait, [ZoneBucket] judges the attempts. `4410` inside
 * the `4409` hold, repeated `welcome` then `4410` rounds, 60 s connections, and a wall clock set back.
 */
class ReconnectHoldLoopTest {
    private val f = StateFixture()
    private val backoff = ReconnectBackoff({ f.clock }, { 0.0 })
    private val zone = ZoneBucket()
    private val start: Instant = f.clock

    /** The caller's rule for one answer: an immediate reconnect is outside the sequence, a floor goes to a refusal. */
    private fun waitAfter(next: Next): Duration =
        when (next) {
            Next.ReconnectNow -> Duration.ZERO.also { backoff.onSuperseded() }
            is Next.Backoff -> next.atLeast?.let { backoff.onRefused(it) } ?: backoff.onDropped(f.clock)
            else -> error("no reconnect for $next")
        }

    /** One connection that is welcomed, stays up [upSeconds] and is closed with [code]; returns the next attempt. */
    private fun round(
        code: Int,
        upSeconds: Long,
    ): Pair<Next, Instant> {
        f.states.onConnected()
        backoff.onConnected(f.clock)
        f.advance(upSeconds)
        val next = f.states.on(LinkEvent.Closed(code)).next
        return next to f.clock.plus(waitAfter(next))
    }

    @Test
    fun `a 4410 inside the 4409 hold waits out the hold with the step not reset, and is immediate again after it`() {
        f.states.on(LinkEvent.Closed(4409))
        f.advance(1)
        val next = f.states.on(LinkEvent.Closed(4410)).next
        assertEquals(Next.Backoff(Duration.ofSeconds(59)), next)
        assertEquals(Duration.ofSeconds(59), waitAfter(next), "max(59 s, step 1)")
        assertEquals(2, backoff.step, "one step taken, none reset")
        f.advance(58)
        assertFalse(f.states.mayConnect(), "+59 s")
        f.advance(1)
        assertTrue(f.states.mayConnect(), "+60 s")
        assertEquals(Next.ReconnectNow, round(4410, 1).first, "after the hold a 4410 is immediate again")
        assertEquals(2, backoff.step)
    }

    @Test
    fun `4409 then 4410 on every attempt for 10 minutes - each attempt is past the hold and the zone rejects none`() {
        var attempt = start
        while (attempt.isBefore(start.plus(Duration.ofMinutes(10)))) {
            f.clock = attempt
            assertTrue(f.states.mayConnect(), "attempt at $attempt is inside a hold")
            assertTrue(zone.take(attempt))
            f.states.on(LinkEvent.Closed(4409))
            f.advance(1)
            val next = f.states.on(LinkEvent.Closed(4410)).next
            assertNotEquals(Next.ReconnectNow, next)
            attempt = f.clock.plus(waitAfter(next))
        }
        assertEquals(0, zone.rejected)
        assertTrue(zone.taken in 9..11, "one attempt a minute: ${zone.taken}")
    }

    @Test
    fun `100 rounds of welcome then 4410 alternate immediate and backoff, the step only grows, no zone reject`() {
        val nexts = mutableListOf<Next>()
        val steps = mutableListOf<Int>()
        var attempt = start
        repeat(ROUNDS) {
            f.clock = attempt
            zone.take(attempt)
            val (next, again) = round(4410, 1)
            nexts += next
            steps += backoff.step
            attempt = again
        }
        assertEquals(List(ROUNDS) { if (it % 2 == 0) Next.ReconnectNow else Next.Backoff() }, nexts)
        assertTrue(steps.zipWithNext().all { (before, after) -> after >= before }, "the step never went back: $steps")
        assertEquals(7, backoff.step)
        assertEquals(0, zone.rejected)
    }

    @Test
    fun `welcome, 60 s up, 4410 - every round is immediate, the step stays, and the up time counts to the next drop`() {
        var attempt = start
        repeat(3) { backoff.onDropped(start) }
        repeat(20) {
            f.clock = attempt
            assertTrue(zone.take(attempt))
            val (next, again) = round(4410, 60)
            assertEquals(Next.ReconnectNow, next)
            attempt = again
        }
        assertEquals(4, backoff.step, "no wait was taken during the 4410 rounds")
        f.clock = attempt
        f.states.onConnected()
        backoff.onConnected(f.clock)
        f.advance(1)
        assertEquals(Duration.ofSeconds(1), backoff.onDropped(f.clock), "20 min up across the 4410 rounds: back to 1 s")
        assertEquals(2, backoff.step)
        assertEquals(0, zone.rejected)
    }

    @Test
    fun `a wall clock set back inside the 4409 hold only lengthens it`() {
        f.states.on(LinkEvent.Closed(4409))
        f.clock = start.minus(Duration.ofHours(1))
        assertFalse(f.states.mayConnect())
        val next = f.states.on(LinkEvent.Closed(4410)).next
        assertEquals(Next.Backoff(Duration.ofSeconds(HOUR_AND_HOLD)), next, "the whole hour and the rest of the hold")
        f.advance(HOUR_AND_HOLD - 1)
        assertFalse(f.states.mayConnect())
        f.advance(1)
        assertTrue(f.states.mayConnect())
    }

    private companion object {
        const val ROUNDS = 100
        const val HOUR_AND_HOLD = 3_660L
    }
}
