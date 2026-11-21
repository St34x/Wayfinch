// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant
import java.util.Random

/**
 * Edges of [ReconnectBackoff] (T1.24g QA): the exact bounds of every step under every jitter, the millisecond edge of
 * the 60 s rule, the caps after a long run, the floors of a refusal, an up time that goes backwards, and the order of
 * `onSuperseded()` and `onConnected()`.
 */
class ReconnectBackoffEdgeTest {
    private val start: Instant = Instant.parse("2026-10-26T10:00:00Z")

    private fun backoff(jitter: () -> Double = { 0.0 }) = ReconnectBackoff({ start }, jitter)

    private fun at(millis: Long): Instant = start.plusMillis(millis)

    private fun ReconnectBackoff.dropsTo(target: Int) {
        while (step < target) onDropped(start)
    }

    @Test
    fun `every step under every jitter is within four fifths to all of its base, and more jitter is never longer`() {
        val shares = listOf(0.0, 0.1, 0.25, 0.5, 0.75, 0.999, 1.0)
        val waits = shares.map { share -> backoff { share }.let { b -> List(STEPS.size) { b.onDropped(start) } } }
        STEPS.indices.forEach { i ->
            val base = Duration.ofSeconds(STEPS[i])
            val column = waits.map { it[i] }
            column.forEach { assertTrue(it <= base && it >= base.multipliedBy(4).dividedBy(5), "step ${i + 1}: $it") }
            assertEquals(base, column.first(), "jitter 0 is the base of step ${i + 1}")
            assertEquals(base.multipliedBy(4).dividedBy(5), column.last(), "jitter 1 is a fifth off step ${i + 1}")
            assertTrue(column.zipWithNext().all { (less, more) -> more <= less }, "step ${i + 1}: $column")
        }
    }

    @Test
    fun `jitter just outside 0 to 1 counts as none and the jitter source is asked once per wait`() {
        listOf(Math.nextUp(1.0), -Double.MIN_VALUE, Double.NEGATIVE_INFINITY, Double.MAX_VALUE).forEach { bad ->
            assertEquals(Duration.ofSeconds(1), backoff { bad }.onDropped(start), "jitter $bad")
        }
        var asked = 0
        val b =
            backoff {
                asked++
                0.5
            }
        b.onDropped(start)
        b.onRefused(null)
        b.onRefused(Duration.ofSeconds(HOUR))
        b.onConnected(start)
        b.onSuperseded()
        assertEquals(3, asked, "onDropped and onRefused ask once each; onConnected and onSuperseded not at all")
    }

    @Test
    fun `an up time of 59999 ms continues the sequence and 60000 ms ends it`() {
        val b = backoff()
        b.dropsTo(4)
        b.onConnected(at(0))
        assertEquals(Duration.ofSeconds(8), b.onDropped(at(59_999)))
        assertEquals(5, b.step)
        b.onConnected(at(0))
        assertEquals(Duration.ofSeconds(1), b.onDropped(at(60_000)))
        assertEquals(2, b.step)
    }

    @Test
    fun `after thousands of drops and refusals the step stays at 7 and the wait at 60 s`() {
        val b = backoff()
        val drops = List(THOUSAND) { b.onDropped(start) }
        assertEquals(List(THOUSAND - STEPS_TO_CAP) { Duration.ofSeconds(60) }, drops.drop(STEPS_TO_CAP))
        assertEquals(7, b.step)
        assertEquals(List(THOUSAND) { Duration.ofSeconds(60) }, List(THOUSAND) { b.onRefused(null) })
        assertEquals(7, b.step)
    }

    @Test
    fun `a refusal floor below the step gives the step, one above gives the floor, one out of range throws`() {
        listOf(null, Duration.ofMillis(1)).forEach {
            assertEquals(Duration.ofSeconds(2), backoff().apply { dropsTo(2) }.onRefused(it), "floor $it")
        }
        listOf(Duration.ZERO, Duration.ofSeconds(-5), Duration.ofSeconds(-HOUR), Duration.ofSeconds(HOUR + 1)).forEach {
            assertThrows<IllegalArgumentException>("floor $it") { backoff().onRefused(it) }
        }
        assertEquals(Duration.ofSeconds(4), backoff().apply { dropsTo(3) }.onRefused(Duration.ofSeconds(4)))
        assertEquals(Duration.ofMillis(4_001), backoff().apply { dropsTo(3) }.onRefused(Duration.ofMillis(4_001)))
        assertEquals(Duration.ofSeconds(61), backoff().apply { dropsTo(7) }.onRefused(Duration.ofSeconds(61)))
        assertEquals(Duration.ofSeconds(HOUR), backoff().onRefused(Duration.ofSeconds(HOUR)))
    }

    @Test
    fun `a jittered step that falls below the floor is lifted to the floor, whatever the jitter`() {
        val random = Random(SEED)
        val b = ReconnectBackoff({ start }, random::nextDouble)
        repeat(ROUNDS) {
            val floor = Duration.ofMillis(1L + random.nextInt(FLOOR_RANGE_MILLIS))
            val wait = b.onRefused(floor)
            assertTrue(wait >= floor, "$wait under the floor $floor")
            assertTrue(wait <= maxOf(floor, Duration.ofSeconds(60)), "$wait over both the floor and 60 s")
        }
        val largest = backoff { Math.nextDown(1.0) }.apply { dropsTo(7) }
        assertEquals(Duration.ofSeconds(60), largest.onRefused(Duration.ofSeconds(60)), "the floor beats a 48 s step")
    }

    @Test
    fun `a drop that the clock puts before the welcome never resets the step and never gives a negative wait`() {
        val b = backoff()
        b.dropsTo(4)
        b.onConnected(at(0))
        assertEquals(Duration.ofSeconds(8), b.onDropped(at(-HOUR * 1000)), "an hour back")
        b.onConnected(at(HOUR * 1000))
        assertEquals(Duration.ofSeconds(16), b.onDropped(at(0)), "the welcome an hour in the future")
        b.onConnected(at(0))
        assertEquals(Duration.ofSeconds(32), b.onDropped(at(-1)), "one millisecond before the welcome")
        assertTrue(listOf(b.onDropped(at(-HOUR)), b.onRefused(null)).all { !it.isNegative && !it.isZero })
    }

    @Test
    fun `a 4410 before any welcome, or twice in a row, does not change the step and the next welcome starts fresh`() {
        val b = backoff()
        b.dropsTo(3)
        b.onSuperseded()
        b.onSuperseded()
        assertEquals(3, b.step)
        b.onConnected(at(0))
        assertEquals(Duration.ofSeconds(1), b.onDropped(at(60_000)), "no earlier welcome: counted from this one")
        b.dropsTo(3)
        b.onConnected(at(0))
        b.onSuperseded()
        b.onSuperseded()
        b.onConnected(at(30_000))
        assertEquals(Duration.ofSeconds(1), b.onDropped(at(60_000)), "two 4410 in a row: the first welcome counts")
    }

    @Test
    fun `a refusal after a 4410 forgets the old up time, so the next welcome is counted from its own time`() {
        val b = backoff()
        b.dropsTo(3)
        b.onConnected(at(0))
        b.onSuperseded()
        assertEquals(Duration.ofSeconds(4), b.onRefused(null))
        b.onConnected(at(100_000))
        assertEquals(Duration.ofSeconds(8), b.onDropped(at(159_999)), "59.999 s after the new welcome")
        b.onConnected(at(200_000))
        assertEquals(Duration.ofSeconds(1), b.onDropped(at(260_000)), "60 s after the new welcome")
    }

    private companion object {
        val STEPS = listOf(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L, 60L)
        const val HOUR = 3600L
        const val THOUSAND = 1000
        const val STEPS_TO_CAP = 6
        const val ROUNDS = 300
        const val FLOOR_RANGE_MILLIS = 90_000
        const val SEED = 2026_10_26L
    }
}
