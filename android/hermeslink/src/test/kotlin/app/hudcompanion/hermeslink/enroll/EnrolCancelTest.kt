// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * T1.389 (ARC-7, E97 "Codes don't match"): a running send can be stopped: its socket closes at once (not after the
 * 360 s wait) and it gives `Cancelled`, the pending key abandoned and nothing stored; a stop before the send posts
 * nothing; `arm` clears a stop so the next attempt posts again.
 */
class EnrolCancelTest {
    private val wire = EnrolWire(Duration.ofSeconds(LONG_WAIT_S))
    private val server = wire.server
    private val pool = Executors.newSingleThreadExecutor()

    @AfterEach
    fun stop() {
        pool.shutdownNow()
        wire.stop()
    }

    @Test
    fun `a send held by the server is cancelled at once and gives Cancelled with nothing stored`() {
        wire.fx.serve()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val running = pool.submit<EnrolOutcome> { wire.send() }
        wire.fx.taken() // the request is on the server: the attempt waits for the root-side confirmation card
        val started = System.nanoTime()
        wire.client.cancel()
        val outcome = running.get(DONE_S, TimeUnit.SECONDS)
        val millis = Duration.ofNanos(System.nanoTime() - started).toMillis()
        assertEquals(EnrolOutcome.Cancelled, outcome)
        assertTrue(millis < MAX_STOP_MS, "the stop took $millis ms")
        assertEquals(EnrolResult.Cancelled, wire.settled(outcome))
        assertEquals(1, wire.abandoned)
        assertEquals(0, wire.stored)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a stop before the send posts nothing, and arm lets the next attempt post`() {
        wire.fx.serve()
        server.enqueue(MockResponse().setResponseCode(NOT_FOUND))
        wire.client.cancel()
        assertEquals(EnrolOutcome.Cancelled, wire.send())
        assertEquals(0, server.requestCount)
        wire.client.arm()
        assertEquals(EnrolResult.CodeGone, wire.settled(wire.send()))
        assertEquals(1, server.requestCount)
    }

    private companion object {
        const val LONG_WAIT_S = 300L
        const val DONE_S = 10L
        const val MAX_STOP_MS = 5_000L
        const val NOT_FOUND = 404
    }
}
