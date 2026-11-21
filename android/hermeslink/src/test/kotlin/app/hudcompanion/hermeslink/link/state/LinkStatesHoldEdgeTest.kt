// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** Edge cases around holds, re-enrol and update states, reconnects after a welcome, and the end state. */
class LinkStatesHoldEdgeTest {
    private val revoked = LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true)

    @Test
    fun `a marked 403 after a granted try again revokes once and the attempt is not left over`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(4401))
        assertTrue(f.states.tryAgain())
        assertEquals(revoked, f.states.on(upgrade(403, MARKED)))
        assertEquals(1, f.sequence.runCount)
        assertEquals(LinkState.REVOKED, f.states.state)
        assertFalse(f.states.tryAgain(), "no second attempt once revoked")
    }

    @Test
    fun `close 4403 in the update state revokes once and nothing after it moves the state`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(4400))
        assertEquals(revoked, f.states.on(LinkEvent.Closed(4403)))
        listOf(LinkEvent.Closed(4403), upgrade(403, MARKED), LinkEvent.Lost, LinkEvent.Closed(1000)).forEach {
            assertEquals(LinkDecision(LinkState.REVOKED, Next.Stop), f.states.on(it), "$it")
        }
        assertEquals(1, f.sequence.runCount)
    }

    @Test
    fun `Retry-After keeps only whole decimal seconds around spaces and tabs`() {
        val cases =
            listOf(
                "  7" to 7L,
                "7  " to 7L,
                "\t7\t" to 7L,
                "007" to 7L,
                "+7" to null,
                "7 s" to null,
                "7,0" to null,
                "7\u0663" to null,
                "\u0663" to null,
                "0x7" to null,
            )
        cases.forEach { (header, seconds) ->
            val next = StateFixture().states.on(upgrade(503, retryAfter = header)).next
            assertEquals(Next.Backoff(seconds?.let { Duration.ofSeconds(it) }), next, "[$header]")
        }
    }

    @Test
    fun `a Retry-After floor is a floor for later events of the same connection and a smaller one never shortens it`() {
        val f = StateFixture()
        f.states.on(upgrade(429, retryAfter = "120"))
        f.advance(30)
        f.states.on(upgrade(503, retryAfter = "5"))
        f.advance(89)
        assertFalse(f.states.mayConnect(), "120 s from the first event not over")
        f.advance(1)
        assertTrue(f.states.mayConnect())
        assertTrue(f.nothingRan())
    }

    @Test
    fun `1000 and 1001 after a welcome following 4410 back off and the next 4410 is immediate again`() {
        listOf(1000, 1001).forEach { code ->
            val f = StateFixture()
            assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(4410)).next)
            f.states.onConnected()
            assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(LinkEvent.Closed(code)))
            assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(4410)).next, "after $code")
            assertTrue(f.nothingRan(), "$code")
        }
    }

    @Test
    fun `a welcome does not end a 4409 hold`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(4409))
        f.states.onConnected()
        f.advance(59)
        assertFalse(f.states.mayConnect())
        f.advance(1)
        assertTrue(f.states.mayConnect())
    }

    @Test
    fun `after revoked a welcome, try again and every event change nothing and run nothing more`() {
        val f = StateFixture()
        f.states.on(upgrade(403, MARKED))
        val events = listOf(LinkEvent.Lost, LinkEvent.Closed(4410), LinkEvent.Closed(4401), LinkEvent.Closed(1000))
        (events + upgrade(401) + upgrade(503, retryAfter = "1")).forEach {
            assertEquals(LinkDecision(LinkState.REVOKED, Next.Stop), f.states.on(it), "$it")
            f.states.onConnected()
            f.advance(DAY)
            assertEquals(LinkState.REVOKED, f.states.state, "$it")
            assertFalse(f.states.mayConnect(), "$it")
            assertFalse(f.states.tryAgain(), "$it")
        }
        assertEquals(1, f.sequence.runCount)
        assertEquals(1, f.hookRuns.get())
    }
}

private const val DAY = 24 * 3600L
