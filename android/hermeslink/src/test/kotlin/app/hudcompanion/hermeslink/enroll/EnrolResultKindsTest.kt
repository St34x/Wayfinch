// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.time.Duration

/**
 * T1.389 (ARC-7, E24, E26, E29, E31, E31a, E32, E32a; UX-LINK-11..13, H-26) on the real client over TLS, then the
 * shipped [settle]: each answer or failure gives its own result kind, before-the-request-left keeps the code, and no
 * kind but `Stored` stores anything.
 */
class EnrolResultKindsTest {
    private val wire = EnrolWire()
    private val server = wire.server

    @AfterEach
    fun stop() = wire.stop()

    private fun answeredWith(response: MockResponse): EnrolResult {
        wire.fx.serve()
        server.enqueue(response)
        return wire.settled(wire.send())
    }

    @Test
    fun `UX-LINK-13 - a 400 is Failed, nothing stored, and no log line names the operator`() {
        assertEquals(EnrolResult.Failed, answeredWith(MockResponse().setResponseCode(BAD_REQUEST)))
        assertEquals(0, wire.stored)
        assertEquals(1, wire.abandoned)
        assertTrue(wire.lines.none { "operator" in it.lowercase() }, wire.lines.toString())
    }

    @Test
    fun `a 413 and an unexpected 500 are Failed too`() {
        assertEquals(EnrolResult.Failed, answeredWith(MockResponse().setResponseCode(TOO_LARGE)))
        server.enqueue(MockResponse().setResponseCode(SERVER_ERROR))
        assertEquals(EnrolResult.Failed, wire.settled(wire.send()))
    }

    @Test
    fun `E24 - a 404 is CodeGone`() {
        assertEquals(EnrolResult.CodeGone, answeredWith(MockResponse().setResponseCode(NOT_FOUND)))
    }

    @Test
    fun `UX-LINK-12 - a 503 with Retry-After 60 is Busy for 60 s`() {
        val busy = MockResponse().setResponseCode(UNAVAILABLE).setHeader("Retry-After", "60")
        assertEquals(EnrolResult.Busy(Duration.ofSeconds(BUSY_S)), answeredWith(busy))
    }

    @Test
    fun `a 429 with a huge Retry-After waits at most 10 min, a 503 without or with a date waits zero`() {
        val huge = MockResponse().setResponseCode(RATE_LIMITED).setHeader("Retry-After", "999999999")
        assertEquals(EnrolResult.Busy(MAX_RETRY_AFTER), answeredWith(huge))
        assertEquals(Duration.ofMinutes(MAX_MIN), MAX_RETRY_AFTER)
        server.enqueue(MockResponse().setResponseCode(UNAVAILABLE))
        assertEquals(EnrolResult.Busy(Duration.ZERO), wire.settled(wire.send()))
        server.enqueue(
            MockResponse().setResponseCode(UNAVAILABLE).setHeader("Retry-After", "Wed, 21 Oct 2026 07:28:00 GMT"),
        )
        assertEquals(EnrolResult.Busy(Duration.ZERO), wire.settled(wire.send()))
        server.enqueue(MockResponse().setResponseCode(UNAVAILABLE).setHeader("Retry-After", "-5"))
        assertEquals(EnrolResult.Busy(Duration.ZERO), wire.settled(wire.send()))
    }

    @Test
    fun `a Retry-After on a 400 is ignored`() {
        wire.fx.serve()
        server.enqueue(MockResponse().setResponseCode(BAD_REQUEST).setHeader("Retry-After", "60"))
        val outcome = wire.send()
        assertEquals(Duration.ZERO, (outcome as EnrolOutcome.Answered).retryAfter)
    }

    @Test
    fun `E32a - a connection dropped after the request left is Lost, one request`() {
        val dropped = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        assertEquals(EnrolResult.Lost, answeredWith(dropped))
        assertEquals(1, server.requestCount)
        assertEquals(EnrolWire.CODE, codeOf(wire.takenBody()))
    }

    @Test
    fun `E29 - no answer within the wait is AskNewLink`() {
        val short = EnrolWire(Duration.ofSeconds(1))
        try {
            short.fx.serve()
            short.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val outcome = short.send()
            assertTrue((outcome as EnrolOutcome.NoAnswer).timedOut, outcome.toString())
            assertEquals(EnrolResult.AskNewLink, short.settled(outcome))
        } finally {
            short.stop()
        }
    }

    @Test
    fun `E26 - a server outside the pins is Unverified with no request`() {
        wire.fx.serve(signer = wire.fx.unrelatedRoot)
        assertEquals(EnrolResult.Unverified, wire.settled(wire.send()))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `UX-LINK-11, H-26 - no connection is Offline and the same request is posted unchanged once it works`() {
        wire.fx.serve()
        val closed = ServerSocket(0).use { it.localPort }
        val offline = wire.payload("https://${server.hostName}:$closed")
        val request = wire.request(offline)
        assertEquals(EnrolResult.Offline, wire.settled(wire.client.send(offline, request)))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(NOT_FOUND))
        assertEquals(EnrolResult.CodeGone, wire.settled(wire.client.send(wire.payload(), request)))
        assertEquals(request.body, wire.takenBody(), "Try again posts the kept code")
    }

    private fun codeOf(body: String): String? = Regex("\"code\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)

    private companion object {
        const val BAD_REQUEST = 400
        const val NOT_FOUND = 404
        const val TOO_LARGE = 413
        const val RATE_LIMITED = 429
        const val SERVER_ERROR = 500
        const val UNAVAILABLE = 503
        const val BUSY_S = 60L
        const val MAX_MIN = 10L
    }
}
