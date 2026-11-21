// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * The refill timing of the [ZoneBucket] model (T1.24g QA): the zone tests are only worth as much as the model they
 * run against, so the model's own edges are pinned here: the exact millisecond a token comes back, the burst as the
 * ceiling, a rejected attempt that keeps the credit that flowed in, and time that goes backwards.
 */
class ZoneBucketRefillTest {
    private val start: Instant = Instant.parse("2026-10-26T10:00:00Z")

    private fun at(millis: Long): Instant = start.plusMillis(millis)

    private fun ZoneBucket.drain() = repeat(BURST) { assertTrue(take(start)) }

    @Test
    fun `a token is back after exactly 2 s and not a millisecond sooner, and a rejection keeps the credit`() {
        val zone = ZoneBucket()
        zone.drain()
        assertFalse(zone.take(at(1_999)))
        assertFalse(zone.take(at(1_999)), "the same instant again: still no token")
        assertTrue(zone.take(at(2_000)), "the 1 ms that the rejection saw was not lost")
        assertFalse(zone.take(at(2_000)))
        assertEquals(BURST + 1, zone.taken)
        assertEquals(3, zone.rejected)
    }

    @Test
    fun `20 s of quiet refill the whole burst, an hour of quiet gives no more than the burst`() {
        listOf(20_000L, 3_600_000L).forEach { quiet ->
            val zone = ZoneBucket()
            zone.drain()
            assertEquals(List(BURST) { true } + false, List(BURST + 1) { zone.take(at(quiet)) }, "after $quiet ms")
        }
        val partial = ZoneBucket()
        partial.drain()
        assertEquals(List(5) { true } + false, List(6) { partial.take(at(10_000)) }, "10 s are five tokens")
    }

    @Test
    fun `at one attempt every 1500 ms the 38th attempt is the first one rejected`() {
        val zone = ZoneBucket()
        val results = List(40) { zone.take(at(it * 1_500L)) }
        assertEquals(37, results.indexOfFirst { !it }, "credit falls 500 ms an attempt from 20 s: 37 pass")
        assertTrue(!results[37] && results.drop(38).all { it }, "then 1500 ms of credit are kept")
    }

    @Test
    fun `the rate and burst are parameters - 60 a minute with a burst of 5`() {
        val zone = ZoneBucket(perMinute = 60, burst = 5)
        assertEquals(List(5) { true } + false, List(6) { zone.take(start) })
        assertTrue(zone.take(at(1_000)))
        assertFalse(zone.take(at(1_999)))
    }

    @Test
    fun `an attempt dated before the last one mints no token, and coming back to the later time adds none`() {
        val zone = ZoneBucket()
        zone.drain()
        assertFalse(zone.take(at(-10_000)), "ten seconds before the drain")
        assertFalse(zone.take(start), "back at the drain time: the lost credit is paid back, no more")
        assertFalse(zone.take(at(1_999)))
        assertTrue(zone.take(at(2_000)))
    }

    private companion object {
        const val BURST = 10
    }
}
