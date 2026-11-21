// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.LINK_CONNECTION_SPEC
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.TlsVersion
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Edge cases of the enrol client's own guards: the shape of a pin and of an origin, what a refusal logs, the pool
 * after a failed call, and TLS 1.3 on the retry path too. Throwaway keys made at test time.
 */
class EnrolClientEdgeTest {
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
    private val base64 = Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { SEVEN })

    @AfterEach
    fun stop() = server.shutdown()

    private fun parsed(
        origin: String = "https://enrol.example",
        pins: List<String> = listOf("sha256/$base64"),
    ): EnrolmentPayload.Parsed = EnrolmentPayload.Parsed(origin, originHost(origin), CODE, pins)

    private fun served(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, listOf(fx.rootPin()))

    private fun client() = EnrolClient(log, fx.clientTrust.trustManager, Duration.ofSeconds(WAIT_S))

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"edgeTokenR2x","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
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

    private fun pinOf(bytes: ByteArray): String = "sha256/" + Base64.getEncoder().encodeToString(bytes)

    private fun assertPinRefused(pin: String) {
        assertEquals("BAD_PINS", unsendable(parsed(pins = listOf(pin))), "pin <$pin>")
    }

    private fun assertOriginRefused(origin: String) {
        assertEquals("BAD_ORIGIN", unsendable(parsed(origin = origin)), "origin <$origin>")
    }

    @Test
    fun `a canonical sha256 pin of 32 bytes is sendable`() {
        assertNull(unsendable(parsed()))
    }

    @Test
    fun `a pin with another case or spelling of the sha256 prefix is not sendable`() {
        val prefixes = listOf("SHA256/", "Sha256/", "sha-256/", "sha256:", "sha1/", "")
        prefixes.forEach { assertPinRefused(it + base64) }
    }

    @Test
    fun `a pin whose base64 has no padding or too much is not sendable`() {
        assertTrue(base64.endsWith("="), "premise: 32 bytes need one pad character")
        assertPinRefused("sha256/" + base64.trimEnd('='))
        assertPinRefused("sha256/$base64=")
    }

    @Test
    fun `a pin with whitespace anywhere is not sendable`() {
        val inside = base64.take(HALF) + " " + base64.drop(HALF)
        val split = base64.take(HALF) + "\n" + base64.drop(HALF)
        val pins = listOf(" sha256/$base64", "sha256/ $base64", "sha256/$base64 ", "sha256/$base64\n")
        (pins + "sha256/$inside" + "sha256/$split").forEach(::assertPinRefused)
    }

    @Test
    fun `a pin in the URL-safe alphabet or with non-zero pad bits is not sendable`() {
        val high = ByteArray(PIN_BYTES) { FB }
        val standard = Base64.getEncoder().encodeToString(high)
        assertTrue('+' in standard && '/' in standard, "premise: the bytes use the characters that differ")
        assertNull(unsendable(parsed(pins = listOf("sha256/$standard"))), "control: the standard alphabet")
        assertPinRefused("sha256/" + Base64.getUrlEncoder().encodeToString(high))
        val alphabet = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '+' + '/'
        val lastIndex = base64.length - 2
        val bumped = alphabet[alphabet.indexOf(base64[lastIndex]) + 1]
        assertPinRefused("sha256/" + base64.substring(0, lastIndex) + bumped + "=")
    }

    @Test
    fun `a pin of 0, 31 or 33 bytes is not sendable`() {
        listOf(0, SHORT_PIN_BYTES, LONG_PIN_BYTES).forEach { assertPinRefused(pinOf(ByteArray(it) { SEVEN })) }
        assertPinRefused("sha256/")
    }

    @Test
    fun `eight good pins are sendable and one bad pin at any place of eight is not`() {
        val good = (1..MAX_PINS).map { n -> pinOf(ByteArray(PIN_BYTES) { n.toByte() }) }
        assertNull(unsendable(parsed(pins = good)), "control: eight good pins")
        good.indices.forEach { bad ->
            val pins = good.mapIndexed { index, pin -> if (index == bad) "sha256/AAAA" else pin }
            assertEquals("BAD_PINS", unsendable(parsed(pins = pins)), "bad pin at index $bad")
        }
        val ninth = pinOf(ByteArray(PIN_BYTES) { (MAX_PINS + 1).toByte() })
        assertTrue(ninth !in good, "premise: the ninth pin is a ninth distinct pin")
        assertEquals("BAD_PINS", unsendable(parsed(pins = good + ninth)), "nine distinct pins")
    }

    @Test
    fun `an https origin with an explicit port, a mixed-case host or an xn-- label is sendable`() {
        val origins = listOf("https://enrol.example:8443", "https://ENROL.Example", "https://xn--bcher-kva.example")
        (origins + "https://192.0.2.7:1").forEach { assertNull(unsendable(parsed(origin = it)), it) }
    }

    @Test
    fun `an origin that is not an https url with a host is not sendable`() {
        val schemes = listOf("https:", "https://", "https://:443", "http://enrol.example", "HTTP://enrol.example")
        (schemes + listOf("wss://enrol.example", "enrol.example", "")).forEach(::assertOriginRefused)
    }

    @Test
    fun `an upper-case host in the origin is pinned and posted to like its lower-case form`() {
        fx.serve()
        server.enqueue(issued())
        val plain = served()
        val upper = server.hostName.uppercase()
        val shouting = plain.copy(origin = plain.origin.replace(server.hostName, upper), host = upper)
        assertNotEquals(plain.origin, shouting.origin, "premise: the host is spelled in upper case")
        val enrol = client()
        val outcome = enrol.send(shouting, checkNotNull(enrol.prepare(shouting, key)))
        assertTrue((outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued, outcome.toString())
        assertEquals(1, server.requestCount)
        assertEquals("/enroll", fx.taken().path)
    }

    @Test
    fun `a payload whose host is not its origin's host is BAD_ORIGIN and sends nothing`() {
        val evil = EnrolmentPayload.Parsed("https://evil.example", "root-side.example", CODE, listOf("sha256/$base64"))
        assertEquals("BAD_ORIGIN", unsendable(evil))
        fx.serve()
        server.enqueue(issued())
        val shown = served().copy(host = "root-side.example")
        val enrol = client()
        assertEquals(EnrolOutcome.NotSent("BAD_ORIGIN"), enrol.send(shown, checkNotNull(enrol.prepare(shown, key))))
        assertEquals(0, server.requestCount, "requests")
        assertEquals(listOf("enrol_send refused reason=BAD_ORIGIN"), lines.toList())
    }

    @Test
    fun `a refused send logs the reason only, never the origin, a pin or the code`() {
        val enrol = client()
        val ready = checkNotNull(enrol.prepare(parsed(), key))
        val secretOrigin = "http://secret-host-sentinel.example/path?token=secret-query-sentinel"
        val badOrigin = parsed(origin = secretOrigin).copy(code = "SECRETCODESENTINEL000")
        assertEquals(EnrolOutcome.NotSent("BAD_ORIGIN"), enrol.send(badOrigin, ready))
        val badPins = parsed(pins = listOf("sha256/SECRETPINSENTINEL")).copy(code = "SECRETCODESENTINEL000")
        assertEquals(EnrolOutcome.NotSent("BAD_PINS"), enrol.send(badPins, ready))
        val expected = listOf("enrol_send refused reason=BAD_ORIGIN", "enrol_send refused reason=BAD_PINS")
        assertEquals(expected, lines.toList())
        assertTrue(lines.none { "sentinel" in it.lowercase() }, lines.toString())
    }

    @Test
    fun `the pool is empty after a call that fails with an IO error`() {
        val (enrol, failing) = idleThenFailing(IOException("failed before the network"))
        val outcome = enrol.exchange(failing, post(served(), "{}"))
        assertEquals(EnrolOutcome.NotSent(NOT_SENT_OFFLINE), outcome) // T1.389: the request never left
        assertEquals(0, failing.connectionPool.connectionCount(), "connections left in the pool")
    }

    @Test
    fun `the pool is empty after a call that fails with an unexpected exception that escapes`() {
        val (enrol, failing) = idleThenFailing(IllegalStateException("not an IO error"))
        assertThrows(IllegalStateException::class.java) { enrol.exchange(failing, post(served(), "{}")) }
        assertEquals(0, failing.connectionPool.connectionCount(), "connections left in the pool")
    }

    /** A client with one idle pooled connection (control-checked) whose next call fails with [failure] at once. */
    private fun idleThenFailing(failure: Exception): Pair<EnrolClient, OkHttpClient> {
        fx.serve()
        server.enqueue(issued())
        val enrol = client()
        val payload = served()
        val base = enrol.client(payload)
        base.newCall(post(payload, "{}")).execute().use { it.body?.string() }
        assertEquals(1, base.connectionPool.connectionCount(), "control: the first call leaves its connection idle")
        return enrol to base.newBuilder().addInterceptor(Interceptor { _ -> throw failure }).build()
    }

    @Test
    fun `the client offers TLS 1_3 and nothing else`() {
        val specs = client().client(parsed()).connectionSpecs
        assertEquals(listOf(LINK_CONNECTION_SPEC), specs)
        assertEquals(listOf(TlsVersion.TLS_1_3), LINK_CONNECTION_SPEC.tlsVersions)
    }

    @Test
    fun `a TLS 1_2-only server is refused before any request although connection retry is switched on`() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(issued())
        val enrol = client()
        val payload = served()
        val retrying =
            enrol
                .client(payload)
                .newBuilder()
                .retryOnConnectionFailure(true)
                .build()
        val outcome = enrol.exchange(retrying, post(payload, "{}"))
        assertTrue(outcome is EnrolOutcome.NotSent, outcome.toString()) // T1.389: before the request left
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `the first post and a resent post after a dropped reused connection both negotiate TLS 1_3`() {
        fx.serve()
        server.enqueue(issued())
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(issued())
        val enrol = client()
        val payload = served()
        val retrying =
            enrol
                .client(payload)
                .newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .retryOnConnectionFailure(true)
                .build()
        val plain =
            Request
                .Builder()
                .url(payload.origin + "/enroll")
                .post("{}".toRequestBody())
                .build()
        repeat(2) { runCatching { retrying.newCall(plain).execute().use { it.body?.string() } } }
        assertEquals(RESENT_REQUESTS, server.requestCount, "premise: the retry path resent once")
        repeat(RESENT_REQUESTS) {
            assertEquals(TlsVersion.TLS_1_3, fx.taken().handshake?.tlsVersion, "request ${it + 1}")
        }
    }

    @Test
    fun `the shipped send negotiates TLS 1_3`() {
        fx.serve()
        server.enqueue(issued())
        val payload = served()
        val enrol = client()
        assertTrue(enrol.send(payload, checkNotNull(enrol.prepare(payload, key))) is EnrolOutcome.Answered)
        assertEquals(TlsVersion.TLS_1_3, fx.taken().handshake?.tlsVersion)
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val PIN_BYTES = 32
        const val SHORT_PIN_BYTES = 31
        const val LONG_PIN_BYTES = 33
        const val MAX_PINS = 8
        const val HALF = 20
        const val SEVEN: Byte = 7
        const val FB: Byte = -5
        const val RESENT_REQUESTS = 3
    }
}
