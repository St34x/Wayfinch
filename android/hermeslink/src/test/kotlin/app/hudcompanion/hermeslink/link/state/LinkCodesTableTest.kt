// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** SAT-PL-54: the code -> state table with a fake clock, over the real classifier and the real sequence. */
class LinkCodesTableTest {
    @Test
    fun `SAT-PL-54 close 4403 and a marked 403 revoke once and never reconnect`() {
        listOf(LinkEvent.Closed(4403), upgrade(403, MARKED)).forEach { first ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true), f.states.on(first), "$first")
            val later = listOf(LinkEvent.Closed(4403), upgrade(403, MARKED), LinkEvent.Lost, LinkEvent.Closed(4410))
            val after = LinkDecision(LinkState.REVOKED, Next.Stop)
            later.forEach { assertEquals(after, f.states.on(it), "$first then $it: not revoked again") }
            f.advance(HOUR)
            assertFalse(f.states.mayConnect(), "$first: no reconnect")
            assertEquals(1, f.sequence.runCount, "$first: one run")
            assertEquals(1, f.hookRuns.get(), "$first: hook ran once")
            assertEquals(LinkState.REVOKED, f.states.state)
        }
    }

    @Test
    fun `SAT-PL-54 unmarked 403 variants show access denied, run no hook and back off`() {
        unmarked403().forEach { (name, event) ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.ACCESS_DENIED, Next.Backoff()), f.states.on(event), name)
            assertTrue(f.nothingRan(), name)
            assertTrue(f.states.mayConnect(), "$name: backoff, then a next attempt")
        }
    }

    @Test
    fun `SAT-PL-54 401 and close 4401 give re-enrol, one try again per tap, no loop, nothing wiped`() {
        listOf(upgrade(401, """{"error":"unauthorized"}"""), LinkEvent.Closed(4401)).forEach { event ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.REENROL, Next.WaitForTap), f.states.on(event), "$event")
            f.advance(HOUR)
            assertFalse(f.states.mayConnect(), "$event: no automatic attempt")
            assertTrue(f.states.tryAgain(), "$event: the tap grants one attempt")
            assertFalse(f.states.tryAgain(), "$event: a second tap before the attempt ends grants none")
            f.states.on(event)
            assertTrue(f.states.tryAgain(), "$event: the next tap after the attempt ended")
            assertTrue(f.nothingRan(), "$event")
        }
    }

    @Test
    fun `try again outside the re-enrol state grants nothing`() {
        val f = StateFixture()
        assertFalse(f.states.tryAgain())
        f.states.on(LinkEvent.Closed(4409))
        assertFalse(f.states.tryAgain())
    }

    @Test
    fun `SAT-PL-54 4409 shows connected elsewhere and allows no reconnect for 60 s`() {
        val f = StateFixture()
        val expected = LinkDecision(LinkState.CONNECTED_ELSEWHERE, Next.Backoff(Duration.ofSeconds(60)))
        assertEquals(expected, f.states.on(LinkEvent.Closed(4409)))
        assertFalse(f.states.mayConnect(), "at once")
        f.advance(59)
        assertFalse(f.states.mayConnect(), "after 59 s")
        f.advance(1)
        assertTrue(f.states.mayConnect(), "after 60 s")
        assertTrue(f.nothingRan())
    }

    @Test
    fun `SAT-PL-54 4400 shows update the app and stops`() {
        val f = StateFixture()
        assertEquals(LinkDecision(LinkState.UPDATE_APP, Next.Stop), f.states.on(LinkEvent.Closed(4400)))
        f.advance(HOUR)
        assertFalse(f.states.mayConnect())
        assertTrue(f.nothingRan())
    }

    @Test
    fun `SAT-PL-54 4410 gives one immediate reconnect, state unchanged, no hook, no wipe`() {
        val f = StateFixture()
        f.states.on(LinkEvent.Closed(1000))
        assertEquals(LinkDecision(null, Next.ReconnectNow), f.states.on(LinkEvent.Closed(4410)))
        assertEquals(LinkState.NO_CONNECTION, f.states.state, "no error state of its own")
        assertTrue(f.states.mayConnect(), "no wait")
        assertEquals(LinkDecision(null, Next.Backoff()), f.states.on(LinkEvent.Closed(4410)), "a second in a row")
        f.states.on(LinkEvent.Lost)
        assertEquals(Next.ReconnectNow, f.states.on(LinkEvent.Closed(4410)).next, "after another event")
        assertTrue(f.nothingRan())
    }

    @Test
    fun `SAT-PL-54 429 and 503 back off with Retry-After clamped to 1 to 3600 s`() {
        listOf(429, 503).forEach { status ->
            RETRY_AFTER.forEach { (header, seconds) ->
                val f = StateFixture()
                val what = "$status Retry-After=$header"
                val event = upgrade(status, """{"error":"unavailable"}""", retryAfter = header)
                val wait = seconds?.let { Duration.ofSeconds(it) }
                assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff(wait)), f.states.on(event), what)
                if (seconds != null) {
                    f.advance(seconds - 1)
                    assertFalse(f.states.mayConnect(), what)
                    f.advance(1)
                }
                assertTrue(f.states.mayConnect(), what)
                assertTrue(f.nothingRan(), what)
            }
        }
    }

    @Test
    fun `SAT-PL-54 1001, 1008, 1009, the other standard codes and network loss back off with no hook`() {
        val events = listOf(1000, 1001, 1008, 1009, 1011, 1013).map { LinkEvent.Closed(it) } + LinkEvent.Lost
        events.forEach { event ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(event), "$event")
            assertTrue(f.states.mayConnect(), "$event")
            assertTrue(f.nothingRan(), "$event")
        }
    }

    @Test
    fun `any other status or close code is a plain backoff, never a revocation`() {
        val events =
            listOf(101, 400, 404, 500).map { upgrade(it, MARKED) } +
                listOf(1002, 3000, 4000, 4402, 4404, 4999).map { LinkEvent.Closed(it) }
        events.forEach { event ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(event), "$event")
            assertTrue(f.nothingRan(), "$event")
        }
    }

    @Test
    fun `the edge's silent 444 is Lost again and again, nothing runs, and a next attempt always follows`() {
        val f = StateFixture()
        repeat(EDGE_DROPS) { n ->
            assertEquals(LinkDecision(LinkState.NO_CONNECTION, Next.Backoff()), f.states.on(LinkEvent.Lost), "drop $n")
            f.advance(HOUR)
            assertTrue(f.states.mayConnect(), "drop $n: a next attempt")
            assertTrue(f.nothingRan(), "drop $n: no hook, no flag, no wipe")
        }
        assertEquals(LinkState.NO_CONNECTION, f.states.state)
    }

    @Test
    fun `the edge's marked 403 revokes only with these exact bytes, one byte off or another type is access denied`() {
        val exact = upgrade(403, MARKED, "application/json")
        assertEquals(LinkDecision(LinkState.REVOKED, Next.Stop, revoked = true), StateFixture().states.on(exact))
        edgeNearMisses().forEach { (name, event) ->
            val f = StateFixture()
            assertEquals(LinkDecision(LinkState.ACCESS_DENIED, Next.Backoff()), f.states.on(event), name)
            assertTrue(f.nothingRan(), name)
        }
    }
}

private const val EDGE_DROPS = 5

/** The marked `403` of the edge with one thing off: a byte, the case, the key, the media type. */
private fun edgeNearMisses(): List<Pair<String, LinkEvent>> =
    listOf(
        "one byte short" to upgrade(403, """{"error":"device_revoke"}"""),
        "one byte more" to upgrade(403, """{"error":"device_revoked1"}"""),
        "one byte changed" to upgrade(403, """{"error":"device_revokeD"}"""),
        "other key" to upgrade(403, """{"err":"device_revoked"}"""),
        "text/html" to upgrade(403, MARKED, "text/html"),
        "nginx page" to upgrade(403, "<h1>403 Forbidden</h1>", "text/html"),
    )

private const val HOUR = 3600L

/** Retry-After header -> the minimum wait in seconds (null: no minimum). */
private val RETRY_AFTER: List<Pair<String?, Long?>> =
    listOf(
        null to null,
        "" to null,
        "0" to 1L,
        "1" to 1L,
        "5" to 5L,
        " 120 " to 120L,
        "3600" to 3600L,
        "3601" to 3600L,
        "99999999999999999999" to 3600L,
        "-5" to null,
        "1.5" to null,
        "Wed, 21 Oct 2026 07:28:00 GMT" to null,
    )
