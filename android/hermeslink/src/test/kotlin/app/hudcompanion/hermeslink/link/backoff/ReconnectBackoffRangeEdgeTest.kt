// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant

/** The `onRefused` range at its edges: 0, 1 ns, 1 ms, 3600 s, 3600 s plus 1 ns, and no side effect on a throw. */
class ReconnectBackoffRangeEdgeTest {
    private val t0: Instant = Instant.parse("2026-10-26T10:00:00Z")

    private fun backoff(jitter: Double = 0.0) = ReconnectBackoff({ t0 }, { jitter })

    @Test
    fun `the floor range is open at zero and closed at 3600 s`() {
        val hour = Duration.ofSeconds(HOUR)
        assertThrows<IllegalArgumentException> { backoff().onRefused(Duration.ZERO) }
        assertThrows<IllegalArgumentException> { backoff().onRefused(hour.plusNanos(1)) }
        assertThrows<IllegalArgumentException> { backoff().onRefused(Duration.ofSeconds(HOUR, 1)) }
        assertThrows<IllegalArgumentException> { backoff().onRefused(Duration.ofNanos(-1)) }
        assertThrows<IllegalArgumentException> { backoff().onRefused(Duration.ofSeconds(Long.MAX_VALUE)) }
        assertThrows<IllegalArgumentException> { backoff().onRefused(Duration.ofSeconds(Long.MIN_VALUE)) }
        assertEquals(hour, backoff().onRefused(hour), "3600 s exactly is accepted")
        assertEquals(hour.minusNanos(1), backoff().onRefused(hour.minusNanos(1)))
        assertEquals(Duration.ofSeconds(1), backoff().onRefused(Duration.ofNanos(1)), "the smallest positive floor")
        assertEquals(Duration.ofSeconds(1), backoff().onRefused(Duration.ofMillis(1)))
        assertEquals(ReconnectBackoff.MAX_REFUSED_FLOOR, hour, "the public limit is the clamp of LinkEvents")
    }

    @Test
    fun `a floor that throws changes nothing - the next wait is still step 1`() {
        val b = backoff()
        assertThrows<IllegalArgumentException> { b.onRefused(Duration.ZERO) }
        assertThrows<IllegalArgumentException> { b.onRefused(Duration.ofSeconds(HOUR + 1)) }
        assertEquals(1, b.step)
        assertEquals(Duration.ofSeconds(1), b.onRefused(null))
        assertEquals(2, b.step)
    }

    @Test
    fun `a floor above the step is waited exactly, jitter shortens the step and never the floor`() {
        listOf(0.0, 0.5, 1.0).forEach { jitter ->
            val floor = Duration.ofSeconds(HOUR)
            assertEquals(floor, backoff(jitter).onRefused(floor), "jitter $jitter")
            assertEquals(Duration.ofSeconds(HALF_MINUTE), backoff(jitter).onRefused(Duration.ofSeconds(HALF_MINUTE)))
        }
        assertEquals(Duration.ofMillis(SHORTENED), backoff(1.0).onRefused(Duration.ofMillis(1)), "step 1 at jitter 1.0")
    }

    @Test
    fun `refusals never reset the step, and a long floor does not move it`() {
        val b = backoff()
        val waits = (1..STEPS).map { b.onRefused(Duration.ofSeconds(HOUR)) }
        assertEquals(List(STEPS) { Duration.ofSeconds(HOUR) }, waits)
        assertEquals(STEPS + 1, b.step)
        val plain = backoff()
        val expected = List(STEPS) { Duration.ofSeconds(1L shl it) }
        assertEquals(expected, List(STEPS) { plain.onRefused(null) }, "the same steps without a floor")
    }

    private companion object {
        const val HOUR = 3600L
        const val HALF_MINUTE = 30L
        const val SHORTENED = 800L
        const val STEPS = 5
    }
}
