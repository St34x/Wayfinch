// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.Next
import app.hudcompanion.hermeslink.link.state.StateFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Random

/**
 * SAT-PL-62 and the T1.24e carry (T1.24g): reconnect loops driven by [ReconnectBackoff] against the [ZoneBucket] model
 * of `glasses_ws_fp` (30 a minute, burst 10) for 10 minutes of fake time are never rejected. Each loop runs with no
 * jitter, the largest jitter and a seeded random one; the model itself is checked to reject a loop that is too fast.
 */
class ReconnectZoneTest {
    private val start = Instant.parse("2026-10-26T10:00:00Z")

    private fun jitters(): List<Pair<String, () -> Double>> =
        listOf("none" to { 0.0 }, "largest" to { LARGEST }, "seeded" to Random(SEED)::nextDouble)

    /** Ten minutes from [from]: each round is one attempt at the zone and returns the time until the next attempt. */
    private fun tenMinutes(
        from: Instant = start,
        round: (Instant) -> Duration,
    ): ZoneBucket {
        val zone = ZoneBucket()
        var at = from
        while (at.isBefore(from.plus(TEN_MINUTES))) {
            zone.take(at)
            at = at.plus(round(at))
        }
        return zone
    }

    private fun assertNeverRejected(
        zone: ZoneBucket,
        what: String,
    ) {
        assertEquals(0, zone.rejected, "$what: rejected by the zone (taken ${zone.taken})")
        assertTrue(zone.taken >= MIN_ATTEMPTS, "$what: only ${zone.taken} attempts, the loop did not run")
    }

    @Test
    fun `the zone model lets a burst of 10 and one attempt every 2 s through and rejects anything faster`() {
        val burst = ZoneBucket()
        assertEquals(List(BURST) { true } + false, List(BURST + 1) { burst.take(start) })
        assertNeverRejected(tenMinutes { Duration.ofSeconds(2) }, "one every 2 s")
        assertTrue(tenMinutes { Duration.ofMillis(TOO_FAST_MILLIS) }.rejected > 0, "one every 1.9 s")
    }

    @Test
    fun `SAT-PL-62 an open-and-drop loop, dropped at once or after a few seconds, is never rejected in 10 minutes`() {
        jitters().forEach { (name, jitter) ->
            listOf(0L, 3L).forEach { up ->
                val b = ReconnectBackoff({ start }, jitter)
                val zone =
                    tenMinutes { at ->
                        b.onConnected(at)
                        Duration.ofSeconds(up).plus(b.onDropped(at.plusSeconds(up)))
                    }
                assertNeverRejected(zone, "up $up s, jitter $name")
            }
            val failing = ReconnectBackoff({ start }, jitter)
            assertNeverRejected(tenMinutes { failing.onDropped(it) }, "lost before any welcome, jitter $name")
        }
    }

    @Test
    fun `429 and 503 - every attempt refused, with or without Retry-After, is never rejected in 10 minutes`() {
        jitters().forEach { (name, jitter) ->
            listOf(null, Duration.ofSeconds(1)).forEach { floor ->
                val b = ReconnectBackoff({ start }, jitter)
                assertNeverRejected(tenMinutes { b.onRefused(floor) }, "floor $floor, jitter $name")
            }
        }
    }

    @Test
    fun `gate carry - welcome then 4410 on every connection, with the backoff's waits, is never rejected`() {
        jitters().forEach { (name, jitter) ->
            val f = StateFixture()
            val b = ReconnectBackoff({ f.clock }, jitter)
            var immediate = 0
            val zone =
                tenMinutes(f.clock) { at ->
                    f.clock = at
                    f.states.onConnected()
                    b.onConnected(at)
                    f.advance(1)
                    val now = f.states.on(LinkEvent.Closed(CERT_SUPERSEDED)).next == Next.ReconnectNow
                    if (now) {
                        immediate++
                        b.onSuperseded()
                    }
                    Duration.ofSeconds(1).plus(if (now) Duration.ZERO else b.onDropped(f.clock))
                }
            assertNeverRejected(zone, "welcome then 4410, jitter $name")
            assertTrue(immediate <= zone.taken / 2 + 1, "immediate $immediate of ${zone.taken}")
        }
    }
}

private val TEN_MINUTES: Duration = Duration.ofMinutes(10)
private val LARGEST = Math.nextDown(1.0)
private const val SEED = 2026_10_26L
private const val BURST = 10
private const val MIN_ATTEMPTS = 10
private const val TOO_FAST_MILLIS = 1_900L
private const val CERT_SUPERSEDED = 4410
