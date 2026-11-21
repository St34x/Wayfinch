// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.backoff

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkEvents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.InputStream
import java.time.Duration
import java.time.Instant

/**
 * T1.24i on `backoff/`: the `onRefused` range pinned to the `Retry-After` clamp of `LinkEvents` (security N3), and
 * `onStopped()` ending the up-time chain (the `onStopped()` half of QA info 2).
 */
class ReconnectBackoffHardeningTest {
    private val t0: Instant = Instant.parse("2026-10-26T10:00:00Z")

    private fun backoff() = ReconnectBackoff({ t0 }, { 0.0 })

    private fun refused(retryAfter: String): LinkEvent.Refused =
        LinkEvents.upgrade(UNAVAILABLE, null, retryAfter, InputStream.nullInputStream())

    @Test
    fun `N3 onRefused takes the clamped Retry-After range only`() {
        val clamped = refused("99999").retryAfter
        assertEquals(ReconnectBackoff.MAX_REFUSED_FLOOR, clamped, "the clamp of LinkEvents is the limit")
        assertEquals(Duration.ofSeconds(HOUR), backoff().onRefused(clamped))
        assertEquals(Duration.ofSeconds(1), backoff().onRefused(refused("0").retryAfter), "clamped up to 1 s")
        assertEquals(Duration.ofSeconds(1), backoff().onRefused(Duration.ofSeconds(1)))
        assertEquals(Duration.ofSeconds(1), backoff().onRefused(null))
        listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofSeconds(HOUR + 1)).forEach {
            assertThrows<IllegalArgumentException>("floor $it") { backoff().onRefused(it) }
        }
    }

    @Test
    fun `onStopped ends the up-time chain - a stop after a 4410 resets no step on the next drop`() {
        val b = backoff()
        while (b.step < STEP) b.onDropped(t0)
        b.onConnected(t0)
        b.onSuperseded()
        b.onStopped()
        b.onConnected(t0.plusSeconds(HOUR))
        assertEquals(Duration.ofSeconds(STEP_WAIT), b.onDropped(t0.plusSeconds(HOUR + UP)), "the step-4 wait, not 1 s")
        assertEquals(STEP + 1, b.step)
    }

    private companion object {
        const val UNAVAILABLE = 503
        const val HOUR = 3600L
        const val STEP = 4
        const val STEP_WAIT = 8L
        const val UP = 11L
    }
}
