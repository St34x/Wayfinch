// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolFailure
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.enroll.EnrolmentRefusal
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** The enrol POST on the wire: redirects, unread bodies, timeouts, the one-shot body and the payload origin. */
class EnrolClientWireEdgeTest {
    private val fx = TlsFixture()
    private val server = fx.server
    private val lines = CopyOnWriteArrayList<String>()
    private val log = EnrolAnswerLog { lines += it }
    private val key =
        EnrolmentKey(
            "hermeslink-id-test",
            KeyLevel.SOFTWARE,
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(EC_BITS) }
                .generateKeyPair(),
        )

    @AfterEach
    fun stop() = server.shutdown()

    private fun payload(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, listOf(fx.rootPin()))

    private fun client(wait: Duration = Duration.ofSeconds(WAIT_S)) =
        EnrolClient(log, fx.clientTrust.trustManager, wait)

    private fun send(wait: Duration = Duration.ofSeconds(WAIT_S)): EnrolOutcome {
        val client = client(wait)
        val payload = payload()
        return client.send(payload, checkNotNull(client.prepare(payload, key)))
    }

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"qaTokenT123b_x9","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
    }

    private fun link(url: String): String {
        val json = """{"version":1,"url":"$url","code":"$CODE","pins":["${fx.rootPin()}"]}"""
        return "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun huge(): Buffer = Buffer().write(ByteArray(HUGE_BYTES) { 'B'.code.toByte() })

    /** [status] with a 4 MB body that arrives at 1 KB per second: reading it would take over an hour. */
    private fun slowHuge(status: Int): MockResponse =
        MockResponse().setResponseCode(status).setBody(huge()).throttleBody(THROTTLE, 1, TimeUnit.SECONDS)

    @Test
    fun `a 3xx answer is never followed and the single-use body is not posted again`() {
        fx.serve()
        val same = fx.origin(server) + "/elsewhere"
        val redirects = REDIRECT_CODES.map { it to same } + (TEMPORARY to "https://other.invalid/enroll")
        redirects.forEach { (code, location) ->
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", location))
        }
        server.enqueue(issued()) // what a followed redirect would receive
        redirects.forEach { (code, _) ->
            val expected = EnrolOutcome.Answered(EnrolAnswer.Failed(EnrolFailure.UNEXPECTED_STATUS))
            assertEquals(expected, send(), "status $code")
        }
        assertEquals(redirects.size, server.requestCount)
        repeat(redirects.size) { assertEquals("/enroll", fx.taken().path) }
        assertTrue(lines.none { "elsewhere" in it || "invalid" in it }, lines.toString())
    }

    @Test
    fun `a non-200 answer with a huge body is closed without reading it`() {
        fx.serve()
        val statuses = listOf(NOT_FOUND, TOO_LARGE, SERVER_ERROR)
        statuses.forEach { server.enqueue(slowHuge(it)) }
        val started = System.nanoTime()
        statuses.forEach { assertTrue(send() is EnrolOutcome.Answered, "status $it") }
        val seconds = Duration.ofNanos(System.nanoTime() - started).seconds
        assertTrue(seconds < SLOW_S, "three answers took $seconds s: the throttled body was read")
        assertTrue(lines.none { "BBBB" in it }, lines.toString())
        assertEquals(listOf("enrol_answer status=404 outcome=REFUSED"), lines.take(1))
    }

    @Test
    fun `a 200 answer over the body bound is a bad answer and is read no further than the bound`() {
        fx.serve()
        server.enqueue(MockResponse().setResponseCode(OK).setBody(huge()))
        assertEquals(EnrolOutcome.Answered(EnrolAnswer.Failed(EnrolFailure.BAD_ANSWER)), send())
        assertEquals(listOf("enrol_answer status=200 outcome=BAD_ANSWER"), lines.toList())
    }

    @Test
    fun `a server that never answers gives NoAnswer after the wait and exactly one request`() {
        fx.serve()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(issued())
        val started = System.nanoTime()
        val outcome = send(Duration.ofSeconds(1))
        val millis = Duration.ofNanos(System.nanoTime() - started).toMillis()
        val type = (outcome as EnrolOutcome.NoAnswer).errorType
        assertTrue(type == "SocketTimeoutException" || type == "InterruptedIOException", type)
        assertTrue(millis in MIN_WAIT_MS..MAX_WAIT_MS, "waited $millis ms")
        assertEquals(1, server.requestCount)
        assertEquals(listOf("enrol_no_answer error=$type"), lines.toList())
    }

    @Test
    fun `a connection dropped in the middle of the 200 body gives NoAnswer and no second request`() {
        fx.serve()
        server.enqueue(issued().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(issued())
        assertTrue(send() is EnrolOutcome.NoAnswer)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a connection closed before the request is read gives NotSent, not the next queued answer`() {
        fx.serve()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(issued())
        val outcome = send()
        assertTrue(outcome is EnrolOutcome.NotSent, outcome.toString()) // T1.389: closed during the handshake
        assertEquals(1, server.requestCount) // one attempt; the queued answer was never asked for
    }

    @Test
    fun `with connection retry on and a plain body a dropped reused connection is posted again`() {
        assertEquals(3, requestsAfterDrop(retry = true, oneShot = false))
    }

    @Test
    fun `the one-shot body alone stops the resend although connection retry is switched on`() {
        assertEquals(2, requestsAfterDrop(retry = true, oneShot = true))
    }

    @Test
    fun `connection retry off alone stops the resend although the body is not one-shot`() {
        assertEquals(2, requestsAfterDrop(retry = false, oneShot = false))
    }

    /**
     * Two POSTs of the enrol body on one HTTP/1.1 client over one kept connection (the first answer is a `200`); the
     * second request is dropped after the server read it, and a third answer waits for a resend. Returns the requests
     * the server counted: 2 is no resend, 3 is one.
     */
    private fun requestsAfterDrop(
        retry: Boolean,
        oneShot: Boolean,
    ): Int {
        fx.serve()
        server.enqueue(issued())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(issued())
        val ready = checkNotNull(client().prepare(payload(), key))
        val http1 =
            client()
                .client(payload())
                .newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .retryOnConnectionFailure(retry)
                .build()
        repeat(2) {
            val body = if (oneShot) OneShotJsonBody(ready.body) else ready.body.toRequestBody(JSON)
            val post =
                Request
                    .Builder()
                    .url(fx.origin(server) + "/enroll")
                    .post(body)
                    .build()
            runCatching { http1.newCall(post).execute().use { it.body?.string() } }
        }
        return server.requestCount
    }

    @Test
    fun `the enrol POST carries only the standard request headers and the exact JSON body`() {
        fx.serve()
        server.enqueue(issued().setHeader("Set-Cookie", "s=1; Path=/").setHeader("Cache-Control", "max-age=3600"))
        assertTrue((send() as EnrolOutcome.Answered).answer is EnrolAnswer.Issued)
        val recorded = fx.taken()
        val names =
            recorded.headers
                .names()
                .map { it.lowercase() }
                .filterNot { it.startsWith(":") } // HTTP/2 pseudo headers
        assertEquals(emptySet<String>(), names.toSet() - STANDARD_HEADERS)
        assertNull(recorded.getHeader("Cookie"))
        assertEquals(recorded.bodySize, recorded.getHeader("Content-Length")?.toLong())
    }

    @Test
    fun `a link whose url has a path, query, fragment or userinfo gives no payload and no request`() {
        fx.serve()
        val origin = fx.origin(server)
        val userinfo = "https://user:pw@${server.hostName}:${server.port}"
        val refused = listOf("$origin/enroll", "$origin/x/", "$origin?a=1", "$origin/?a=1", "$origin#f", userinfo)
        refused.forEach { url ->
            val parsed = EnrolmentPayload.parse(link(url))
            assertEquals(EnrolmentPayload.Refused(EnrolmentRefusal.BAD_URL), parsed, url)
            (parsed as? EnrolmentPayload.Parsed)?.let { client().send(it, checkNotNull(client().prepare(it, key))) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a valid link parses and posts once to the origin enroll path`() {
        fx.serve()
        server.enqueue(issued())
        val parsed = EnrolmentPayload.parse(link(fx.origin(server) + "/")) as EnrolmentPayload.Parsed
        val outcome = client().send(parsed, checkNotNull(client().prepare(parsed, key)))
        assertTrue((outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued)
        assertEquals(1, server.requestCount)
        assertEquals(fx.origin(server) + "/enroll", fx.taken().requestUrl.toString())
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val NOT_FOUND = 404
        const val TOO_LARGE = 413
        const val SERVER_ERROR = 500
        const val TEMPORARY = 307
        val JSON = "application/json".toMediaType()
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val HUGE_BYTES = 4_000_000
        const val THROTTLE = 1024L
        const val SLOW_S = 8L
        const val MIN_WAIT_MS = 900L
        const val MAX_WAIT_MS = 15_000L
        val REDIRECT_CODES = listOf(301, 302, 303, 307, 308)
        val STANDARD_HEADERS =
            setOf("content-type", "content-length", "host", "connection", "accept-encoding", "user-agent")
    }
}
