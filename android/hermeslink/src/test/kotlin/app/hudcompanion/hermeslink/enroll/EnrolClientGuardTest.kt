// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolFailure
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The enrol client's guards over HTTPS MockWebServer (T1.23b): a hand-built payload whose origin or pins the parser
 * would refuse is never sent and gets no client (SEC S-1, N-a, N-b), TLS 1.3 only on the wire (REV S2), OkHttp's
 * `503 Retry-After: 0` follow-up never posts the single-use body again (SEC S-3; the `421` test pins the outcome only:
 * MockWebServer never gives the coalesced HTTP/2 connection OkHttp needs for a `421` resend), the pool is empty after a
 * send (REV N3). Throwaway keys made at test time.
 */
class EnrolClientGuardTest {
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

    /** The payload the parser gives for the fixture server (call after `fx.serve()`: reading the port starts it). */
    private fun valid(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, listOf(fx.rootPin()))

    private fun client() = EnrolClient(log, fx.clientTrust.trustManager, Duration.ofSeconds(WAIT_S))

    private fun send(payload: EnrolmentPayload.Parsed): EnrolOutcome {
        val client = client()
        return client.send(payload, checkNotNull(client.prepare(payload, key)))
    }

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"guardTokenR1","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
    }

    /** [change] of the valid payload is refused with [reason]: no request, one log line, nothing else. */
    private fun assertNotSent(
        reason: String,
        change: (EnrolmentPayload.Parsed) -> EnrolmentPayload.Parsed,
    ) {
        fx.serve()
        server.enqueue(issued())
        assertEquals(EnrolOutcome.NotSent(reason), send(change(valid())))
        assertEquals(0, server.requestCount, "requests")
        assertEquals(listOf("enrol_send refused reason=$reason"), lines.toList())
    }

    private fun pin(
        algorithm: String,
        bytes: ByteArray,
    ): String = algorithm + "/" + Base64.getEncoder().encodeToString(bytes)

    @Test
    fun `SEC S-1 - a payload with no pins is not sent (no fallback to the system roots)`() {
        assertNotSent("BAD_PINS") { it.copy(pins = emptyList()) }
    }

    @Test
    fun `SEC S-1 - a sha1 pin of the pinned root itself is not sent`() {
        val sha1 = MessageDigest.getInstance("SHA-1").digest(fx.serverRoot.certificate.publicKey.encoded)
        assertNotSent("BAD_PINS") { it.copy(pins = listOf(pin("sha1", sha1))) }
    }

    @Test
    fun `SEC S-1 - a 31-byte sha256 pin beside the right one is not sent`() {
        assertNotSent("BAD_PINS") { it.copy(pins = it.pins + pin("sha256", ByteArray(SHORT_PIN_BYTES) { 1 })) }
    }

    @Test
    fun `SEC S-1 - nine pins, the right one among them, are not sent`() {
        val others = (1..MAX_PINS).map { n -> pin("sha256", ByteArray(PIN_BYTES) { n.toByte() }) }
        assertNotSent("BAD_PINS") { it.copy(pins = it.pins + others) }
    }

    @Test
    fun `SEC S-1 - an http origin is not sent`() {
        assertNotSent("BAD_ORIGIN") { it.copy(origin = "http://${server.hostName}:${server.port}") }
    }

    @Test
    fun `SEC N-a - a repeated pin is not sent, as the parser refuses it`() {
        assertNotSent("BAD_PINS") { it.copy(pins = it.pins + it.pins) }
    }

    @Test
    fun `SEC N-a - an origin the parser refuses is not sent, with no request and one line each`() {
        fx.serve()
        server.enqueue(issued())
        val origin = fx.origin(server)
        val hostPort = origin.removePrefix("https://")
        val origins =
            listOf(
                "https://user:pw@$hostPort",
                "$origin/path",
                "$origin/",
                "$origin?x=1",
                "$origin#f",
                "HTTPS://$hostPort",
                "https://${server.hostName}:0${server.port}",
                "https://b\u00fccher.example",
                "https://0x7f.1",
                " $origin",
            )
        val outcomes = origins.map { o -> send(valid().copy(origin = o)) }
        assertEquals(origins.map { EnrolOutcome.NotSent("BAD_ORIGIN") }, outcomes, origins.toString())
        assertEquals(0, server.requestCount, "requests")
        assertEquals(origins.map { "enrol_send refused reason=BAD_ORIGIN" }, lines.toList())
    }

    @Test
    fun `SEC N-b - the internal client() builds no client for a payload send refuses`() {
        fx.serve()
        val refused =
            listOf(
                valid().copy(pins = emptyList()),
                valid().let { it.copy(pins = it.pins + it.pins) },
                valid().copy(origin = fx.origin(server) + "/path"),
                valid().copy(origin = "http://${server.hostName}:${server.port}"),
            )
        refused.forEach { payload ->
            val thrown = assertThrows(IllegalStateException::class.java) { client().client(payload) }
            assertEquals(UNSENDABLE_MESSAGE, thrown.message, payload.toString())
        }
        val pins = client().client(valid()).certificatePinner.pins
        assertEquals(1, pins.size, "control: the valid payload")
    }

    @Test
    fun `SEC S-1 control - eight pins, the right one among them, give one request`() {
        fx.serve()
        server.enqueue(issued())
        val others = (1 until MAX_PINS).map { n -> pin("sha256", ByteArray(PIN_BYTES) { n.toByte() }) }
        val outcome = send(valid().let { it.copy(pins = it.pins + others) })
        assertTrue((outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued, outcome.toString())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `SEC S-3 - a 503 with Retry-After 0 is one request and the single-use body is not posted again`() {
        fx.serve()
        server.enqueue(MockResponse().setResponseCode(UNAVAILABLE).setHeader("Retry-After", "0"))
        server.enqueue(issued()) // what OkHttp's 503 follow-up would receive
        assertEquals(EnrolOutcome.Answered(EnrolAnswer.Failed(EnrolFailure.UNAVAILABLE)), send(valid()))
        assertEquals(1, server.requestCount)
    }

    /** An outcome pin, not a guard test: OkHttp resends a `421` only on a coalesced HTTP/2 connection (REV N2). */
    @Test
    fun `SEC S-3 outcome pin - a 421 maps to UNEXPECTED_STATUS with one request`() {
        fx.serve()
        server.enqueue(MockResponse().setResponseCode(MISDIRECTED))
        server.enqueue(issued())
        assertEquals(EnrolOutcome.Answered(EnrolAnswer.Failed(EnrolFailure.UNEXPECTED_STATUS)), send(valid()))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `REV N3 - after the answer the client's pool holds no connection`() {
        fx.serve()
        repeat(2) { server.enqueue(issued()) }
        val enrol = client()
        val payload = valid()
        val ready = checkNotNull(enrol.prepare(payload, key))
        val kept = enrol.client(payload)
        kept.newCall(post(payload, ready.body)).execute().use { it.body?.string() }
        assertEquals(1, kept.connectionPool.connectionCount(), "control: a plain call leaves its connection idle")
        kept.connectionPool.evictAll()
        val evicted = enrol.client(payload)
        assertTrue(enrol.exchange(evicted, post(payload, ready.body)) is EnrolOutcome.Answered)
        assertEquals(0, evicted.connectionPool.connectionCount(), "connections left in the pool")
    }

    private fun post(
        payload: EnrolmentPayload.Parsed,
        body: String,
    ): Request =
        Request
            .Builder()
            .url(payload.origin + "/enroll")
            .post(OneShotJsonBody(body))
            .build()

    @Test
    fun `REV S2 - a TLS 1_2-only server is refused before any request`() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(issued())
        val outcome = send(valid())
        assertTrue(outcome is EnrolOutcome.NotSent, outcome.toString()) // T1.389: before the request left
        assertEquals(0, server.requestCount)
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val MISDIRECTED = 421
        const val UNAVAILABLE = 503
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val PIN_BYTES = 32
        const val SHORT_PIN_BYTES = 31
        const val MAX_PINS = 8
        const val UNSENDABLE_MESSAGE = "unsendable payload"
    }
}
