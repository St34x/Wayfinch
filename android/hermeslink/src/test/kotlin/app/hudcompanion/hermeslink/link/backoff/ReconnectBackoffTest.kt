// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.Random

/**
 * T1.24g, the T1.24 notes of 2026-10-17: steps 1, 2, 4 ... 60 s with jitter, the 60 s reset rule (SAT-PL-62), close
 * `4410` outside the sequence, and the `429`/`503` floor that never resets the step. Fake clock, fixed jitter.
 */
class ReconnectBackoffTest {
    private var clock: Instant = Instant.parse("2026-10-26T10:00:00Z")

    private fun backoff(jitter: Double = 0.0) = ReconnectBackoff({ clock }, { jitter })

    private fun later(seconds: Long): Instant = clock.plusSeconds(seconds).also { clock = it }

    private fun ReconnectBackoff.dropsTo(target: Int) {
        while (step < target) onDropped(clock)
    }

    @Test
    fun `steps 1, 2, 4 and on, capped at 60 s, and a drop before any welcome continues the sequence`() {
        val b = backoff()
        val waits = List(STEPS.size) { b.onDropped(clock) }
        assertEquals(STEPS.map { Duration.ofSeconds(it) }, waits)
        assertEquals(LAST_STEP, b.step)
    }

    @Test
    fun `SAT-PL-62 a connection up for 59 s then dropped continues the sequence, one up for 60 s waits 1 s`() {
        val b = backoff()
        b.dropsTo(4)
        b.onConnected(clock)
        assertEquals(seconds(8), b.onDropped(later(59)), "59 s up: the sequence goes on, not 1 s")
        assertEquals(5, b.step)
        b.onConnected(clock)
        assertEquals(seconds(1), b.onDropped(later(60)), "60 s up: back to 1 s")
        assertEquals(2, b.step)
        b.dropsTo(6)
        b.onConnected()
        later(HOUR)
        assertEquals(seconds(1), b.onDropped(), "the clock's time when no instant is given")
    }

    @Test
    fun `4410 at step 3 keeps the step, the refused reconnect waits the step-3 value and the sequence goes on`() {
        val b = backoff()
        b.dropsTo(3)
        b.onConnected(clock)
        later(1)
        b.onSuperseded()
        assertEquals(3, b.step, "the step still 3, not reset to 1 s")
        assertEquals(seconds(4), b.onRefused(null), "the step-3 wait")
        assertEquals(seconds(8), b.onDropped(clock), "the sequence goes on from there")
    }

    @Test
    fun `a 4410 after 60 s up - the next ordinary drop waits 1 s`() {
        val b = backoff()
        b.dropsTo(5)
        b.onConnected(clock)
        later(60)
        b.onSuperseded()
        assertEquals(5, b.step)
        b.onConnected(clock)
        assertEquals(seconds(1), b.onDropped(later(1)))
    }

    @Test
    fun `4410 is not a drop for the 60 s rule, and a 4410 reconnect that fails waits the step from before`() {
        val b = backoff()
        b.dropsTo(5)
        b.onConnected(clock)
        later(30)
        b.onSuperseded()
        b.onConnected(clock)
        assertEquals(seconds(16), b.onDropped(later(29)), "59 s up across the 4410: the sequence goes on")
        b.onConnected(clock)
        later(30)
        b.onSuperseded()
        b.onConnected(clock)
        assertEquals(seconds(1), b.onDropped(later(30)), "60 s up across the 4410: back to 1 s")
        b.dropsTo(4)
        b.onConnected(clock)
        later(HOUR)
        b.onSuperseded()
        assertEquals(seconds(8), b.onDropped(later(1)), "the reconnect failed before its welcome: no reset")
    }

    @Test
    fun `429 and 503 wait max(floor, next step), the next step without a floor, and a refusal never resets`() {
        val b = backoff()
        assertEquals(seconds(30), b.onRefused(seconds(30)), "a floor above step 1")
        assertEquals(2, b.step, "the floor still took a step")
        assertEquals(seconds(2), b.onRefused(null), "no floor: the step")
        assertEquals(seconds(4), b.onRefused(seconds(3)), "a floor below the step")
        b.onConnected(clock)
        later(HOUR)
        assertEquals(seconds(8), b.onRefused(seconds(1)), "an hour after a welcome a refusal still does not reset")
        val waits = List(STEPS.size) { b.onRefused(null) }
        assertTrue(waits.zipWithNext().all { (a, c) -> c >= a }, waits.toString())
        assertEquals(seconds(60), waits.last())
        assertEquals(seconds(HOUR), b.onRefused(seconds(HOUR)), "the clamped 3600 s floor is kept")
    }

    @Test
    fun `jitter shortens a wait by at most a fifth, never passes 60 s, and a bad jitter value counts as none`() {
        val random = Random(SEED)
        val b = ReconnectBackoff({ clock }, random::nextDouble)
        val shortened =
            List(ROUNDS) {
                val base = baseOf(b.step)
                val wait = b.onDropped(clock)
                assertTrue(wait <= base && wait >= base.multipliedBy(4).dividedBy(5), "$wait for $base")
                wait < base
            }
        assertTrue(shortened.count { it } > ROUNDS / 2, "the jitter did shorten waits")
        listOf(-0.5, 1.5, Double.NaN, Double.POSITIVE_INFINITY).forEach { bad ->
            assertEquals(seconds(1), backoff(bad).onDropped(clock), "jitter $bad")
        }
        assertEquals(Duration.ofMillis(800), backoff(1.0).onDropped(clock), "the largest jitter: a fifth off")
    }

    private fun seconds(value: Long): Duration = Duration.ofSeconds(value)

    private fun baseOf(step: Int): Duration = seconds(STEPS[minOf(step, LAST_STEP) - 1])
}

private val STEPS = listOf(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L, 60L)
private const val LAST_STEP = 7
private const val HOUR = 3600L
private const val ROUNDS = 200
private const val SEED = 2026_10_26L
