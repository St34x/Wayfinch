// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.FakePrefs
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * QA acceptance rows for T1.389 (Covers H-26, PH14, ARC-7, UX-LINK-11..13, SEC-SPEC-09), written from the
 * Given/When/Then
 * of the spec, not from the developer's tests: the Then (the result kind, the code kept, the wait, the identity) is the
 * oracle. Real TLS MockWebServer through the shipped [EnrolClient] and [settle].
 */
class EnrolQaAcceptanceTest {
    @TempDir
    lateinit var dir: File

    private val wire = EnrolWire(Duration.ofSeconds(LONG_WAIT_S))
    private val server = wire.server
    private val pool = Executors.newSingleThreadExecutor()

    @AfterEach
    fun stop() {
        pool.shutdownNow()
        wire.stop()
    }

    private fun settledAnswer(response: MockResponse): EnrolResult {
        server.enqueue(response)
        return wire.settled(wire.send())
    }

    // UX-LINK-11, H-26, PH14: offline keeps the code, and Try again needs no paste.

    @Test
    fun `UX-LINK-11 two offline tries in a row keep the code and the third posts the same bytes once`() {
        wire.fx.serve()
        val closed = java.net.ServerSocket(0).use { it.localPort }
        val offline = wire.payload("https://${server.hostName}:$closed")
        val request = wire.request(offline)
        repeat(TRIES) { assertEquals(EnrolResult.Offline, wire.settled(wire.client.send(offline, request))) }
        assertEquals(0, server.requestCount, "nothing left the phone while offline")
        server.enqueue(MockResponse().setResponseCode(NOT_FOUND))
        assertEquals(EnrolResult.CodeGone, wire.settled(wire.client.send(wire.payload(), request)))
        assertEquals(1, server.requestCount)
        assertEquals(request.body, wire.takenBody(), "the kept code is what is posted")
    }

    @Test
    fun `UX-LINK-11 a host that does not resolve is Offline, not Lost and not AskNewLink`() {
        wire.fx.serve()
        val unknown =
            EnrolmentPayload.Parsed(
                "https://no-such-host.invalid:$PORT",
                "no-such-host.invalid",
                EnrolWire.CODE,
                listOf(wire.fx.rootPin()),
            )
        val outcome = wire.client.send(unknown, wire.request(unknown))
        assertEquals(EnrolResult.Offline, wire.settled(outcome), outcome.toString())
        assertEquals(0, server.requestCount)
    }

    // ARC-7: before the request left (code kept) vs after (code may be used).

    @Test
    fun `ARC-7 pin mismatch twice is Unverified twice and no request reaches the server`() {
        wire.fx.serve(signer = wire.fx.unrelatedRoot)
        repeat(TRIES) { assertEquals(EnrolResult.Unverified, wire.settled(wire.send())) }
        assertEquals(0, server.requestCount)
        assertEquals(TRIES, wire.abandoned)
    }

    @Test
    fun `ARC-7 a drop after the request left is Lost and never Offline, one request, pending key abandoned`() {
        wire.fx.serve()
        val result = settledAnswer(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertEquals(EnrolResult.Lost, result)
        assertEquals(1, server.requestCount)
        assertEquals(1, wire.abandoned)
    }

    // UX-LINK-12: busy with Retry-After.

    @Test
    fun `UX-LINK-12 a 503 with Retry-After 60 is Busy 60 s and is not retried by the client`() {
        wire.fx.serve()
        val busy = MockResponse().setResponseCode(UNAVAILABLE).setHeader("Retry-After", "60")
        assertEquals(EnrolResult.Busy(Duration.ofSeconds(BUSY_S)), settledAnswer(busy))
        assertEquals(1, server.requestCount)
        assertEquals(0, wire.stored)
    }

    @Test
    fun `UX-LINK-12 Retry-After forms on 429 and 503 give the wait, capped at 10 min, junk gives zero`() {
        wire.fx.serve()
        val cases =
            mapOf(
                "60" to Duration.ofSeconds(BUSY_S),
                " 30 " to Duration.ofSeconds(THIRTY_S),
                "0" to Duration.ZERO,
                "600" to Duration.ofMinutes(MAX_MIN),
                "601" to Duration.ofMinutes(MAX_MIN),
                "99999999" to Duration.ofMinutes(MAX_MIN),
                "30.5" to Duration.ZERO,
                "+30" to Duration.ZERO,
                "1e3" to Duration.ZERO,
                "-1" to Duration.ZERO,
                "" to Duration.ZERO,
                "Wed, 21 Oct 2026 07:28:00 GMT" to Duration.ZERO,
            )
        for (status in listOf(RATE_LIMITED, UNAVAILABLE)) {
            for ((header, wait) in cases) {
                val result = settledAnswer(MockResponse().setResponseCode(status).setHeader("Retry-After", header))
                assertEquals(EnrolResult.Busy(wait), result, "status $status Retry-After '$header'")
            }
        }
    }

    // UX-LINK-13: a 400 is plain Failed (no operator wording at this layer), nothing stored, no Busy/CodeGone kinds.

    @Test
    fun `UX-LINK-13 400 and the other unexpected statuses are Failed, never Busy or CodeGone, Retry-After ignored`() {
        wire.fx.serve()
        val statuses =
            listOf(
                BAD_REQUEST,
                UNAUTHORIZED,
                FORBIDDEN,
                METHOD_NOT_ALLOWED,
                UNPROCESSABLE,
                SERVER_ERROR,
                BAD_GATEWAY,
            )
        for (status in statuses) {
            val response =
                MockResponse()
                    .setResponseCode(status)
                    .setHeader("Retry-After", "60")
                    .setBody("tell the operator")
            assertEquals(EnrolResult.Failed, settledAnswer(response), "status $status")
        }
        assertEquals(0, wire.stored)
        assertTrue(wire.lines.none { "operator" in it.lowercase() }, wire.lines.toString())
    }

    // Cancel: a running attempt can be cancelled; a stop is never lost between arm and execute.

    @Test
    fun `cancel racing the start of a send always ends in Cancelled and never hangs`() {
        wire.fx.serve()
        repeat(RACES) { round ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            wire.client.arm()
            val running = pool.submit<EnrolOutcome> { wire.send() }
            wire.client.cancel()
            assertEquals(EnrolOutcome.Cancelled, running.get(DONE_S, TimeUnit.SECONDS), "round $round")
        }
    }

    @Test
    fun `cancel is idempotent and a late cancel after an answer does not change the next attempt once armed`() {
        wire.fx.serve()
        assertEquals(EnrolResult.CodeGone, settledAnswer(MockResponse().setResponseCode(NOT_FOUND)))
        wire.client.cancel()
        wire.client.cancel()
        wire.client.arm()
        assertEquals(EnrolResult.CodeGone, settledAnswer(MockResponse().setResponseCode(NOT_FOUND)))
        assertEquals(2, server.requestCount)
    }

    // SEC-SPEC-09: the marked 403 on /enroll is Failed; identity and history untouched (token store, flag, spy).

    @Test
    fun `SEC-SPEC-09 marked 403 variants, repeated, are always Failed and the identity and history stay`() {
        val tokens = TokenStore(SealedFile(File(dir, "token.bin"), SoftwareSealer(), IdentityLog { }, "token"))
        assertTrue(tokens.save(Token(OLD_TOKEN)))
        val revoked = mutableListOf<String>()
        val history = mutableListOf("m1", "m2")
        val wiring = RevokeWiring(FakePrefs().prefs, tokens, RevocationLog { revoked += it })
        wiring.sequence.register(RevocationStep.WIPE_CONTENT) { history.clear() }
        wiring.armCanary()
        wire.fx.serve()
        val variants =
            listOf(
                MockResponse().setResponseCode(FORBIDDEN).setHeader("Content-Type", JSON).setBody(MARKED),
                MockResponse().setResponseCode(FORBIDDEN).setBody(MARKED),
                MockResponse()
                    .setResponseCode(FORBIDDEN)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<h1>403</h1>"),
                MockResponse().setResponseCode(FORBIDDEN).setHeader("Content-Type", JSON).setBody(MARKED),
                MockResponse().setResponseCode(FORBIDDEN).setHeader("Content-Type", JSON).setBody(MARKED),
            )
        for ((i, response) in variants.withIndex()) {
            assertEquals(EnrolResult.Failed, settledAnswer(response), "variant $i")
        }
        assertEquals(variants.size, wire.abandoned, "only the pending key, once per attempt")
        assertEquals(0, wire.stored)
        assertEquals(OLD_TOKEN, (tokens.load() as TokenLoad.Present).token.value)
        assertFalse(wiring.flag.isSet())
        assertEquals(listOf("m1", "m2"), history)
        assertEquals(emptyList<String>(), revoked)
        assertEquals(variants.size, server.requestCount, "no resend after a 403")
    }

    @Test
    fun `SEC-SPEC-09 no enroll source sets the revoked flag, wipes the current identity or names a revocation step`() {
        val hits =
            File(SOURCES)
                .walk()
                .filter { it.extension == "kt" }
                .flatMap { f ->
                    f
                        .readLines()
                        .filterNot { COMMENT.matches(it) }
                        .filter { WIPE_PATH.containsMatchIn(it) }
                        .map { "${f.name}: ${it.trim()}" }
                }.toList()
        assertEquals(emptyList<String>(), hits)
    }

    private companion object {
        const val LONG_WAIT_S = 300L
        const val DONE_S = 10L
        const val TRIES = 2
        const val RACES = 15
        const val PORT = 443
        const val BUSY_S = 60L
        const val THIRTY_S = 30L
        const val MAX_MIN = 10L
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val METHOD_NOT_ALLOWED = 405
        const val UNPROCESSABLE = 422
        const val RATE_LIMITED = 429
        const val SERVER_ERROR = 500
        const val BAD_GATEWAY = 502
        const val UNAVAILABLE = 503
        const val JSON = "application/json"
        const val MARKED = """{"error":"device_revoked"}"""
        const val OLD_TOKEN = "old-token-qa-t1389"
        const val SOURCES = "src/main/kotlin/app/hudcompanion/hermeslink/enroll"
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val WIPE_PATH =
            Regex(
                """\bflag\s*\.\s*set\b|\bwipeIdentity\s*\(|\bstores\.(tokens|keys|trust)\.wipe""" +
                    """|\bRevocationStep\b|\bsequence\s*\.\s*run\b""",
            )
    }
}
