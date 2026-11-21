// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.time.Duration

/**
 * `exchange` runs a request only on a client that pins the request's host: the client of payload A holds pins for A's
 * host only, so a post to server B on it would reach B under the system roots. Server B here is trusted by those
 * roots, so only the host check keeps the request away from it. Throwaway keys made at test time.
 */
class EnrolClientExchangeHostTest {
    private val fx = TlsFixture()
    private val serverA = fx.server
    private val serverB = MockWebServer()
    private val enrol = EnrolClient(EnrolAnswerLog { }, fx.clientTrust.trustManager, Duration.ofSeconds(WAIT_S))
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
    fun stop() {
        serverA.shutdown()
        serverB.shutdown()
    }

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"hostTokenR3x","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
    }

    @Test
    fun `a post to another host on the client of payload A throws before any request, and send still posts to A`() {
        fx.serve()
        serverA.enqueue(issued())
        serverB.start(InetAddress.getByName(OTHER_HOST), 0)
        serverB.useHttps(fx.serverCerts(OTHER_HOST).sslSocketFactory(), false)
        serverB.enqueue(issued())
        val payloadA = EnrolmentPayload.Parsed(fx.origin(serverA), serverA.hostName, CODE, listOf(fx.rootPin()))
        assertTrue(serverA.hostName != OTHER_HOST, "premise: A and B have different host names")
        val ready = checkNotNull(enrol.prepare(payloadA, key))
        val toB =
            Request
                .Builder()
                .url("https://$OTHER_HOST:${serverB.port}/enroll")
                .post(OneShotJsonBody(ready.body))
                .build()
        val thrown = assertThrows(IllegalStateException::class.java) { enrol.exchange(enrol.client(payloadA), toB) }
        assertEquals(NOT_PINNED, thrown.message)
        assertEquals(0, serverB.requestCount, "requests that reached B")
        val outcome = enrol.send(payloadA, ready)
        assertTrue((outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued, outcome.toString())
        assertEquals(1, serverA.requestCount, "requests that reached A")
    }

    private fun postTo(
        url: String,
        payload: EnrolmentPayload.Parsed,
    ): Request =
        Request
            .Builder()
            .url(url)
            .post(OneShotJsonBody(checkNotNull(enrol.prepare(payload, key)).body))
            .build()

    @Test
    fun `a client with no pins runs no request, even to a host its trust manager accepts`() {
        fx.serve()
        serverA.enqueue(issued())
        val payloadA = EnrolmentPayload.Parsed(fx.origin(serverA), serverA.hostName, CODE, listOf(fx.rootPin()))
        val unpinned =
            OkHttpClient
                .Builder()
                .sslSocketFactory(fx.clientTrust.sslSocketFactory(), fx.clientTrust.trustManager)
                .build()
        assertTrue(unpinned.certificatePinner.pins.isEmpty(), "premise: the client has no pins")
        val toA = postTo(fx.origin(serverA) + "/enroll", payloadA)
        val thrown = assertThrows(IllegalStateException::class.java) { enrol.exchange(unpinned, toA) }
        assertEquals(NOT_PINNED, thrown.message)
        assertEquals(0, serverA.requestCount, "requests that reached A")
    }

    @Test
    fun `a cleartext post to the pinned host throws before any request`() {
        fx.serve()
        val payloadA = EnrolmentPayload.Parsed(fx.origin(serverA), serverA.hostName, CODE, listOf(fx.rootPin()))
        serverB.start(InetAddress.getByName(serverA.hostName), 0)
        serverB.enqueue(issued())
        val cleartext = postTo("http://${serverA.hostName}:${serverB.port}/enroll", payloadA)
        val clientA = enrol.client(payloadA)
        val thrown = assertThrows(IllegalStateException::class.java) { enrol.exchange(clientA, cleartext) }
        assertEquals(NOT_PINNED, thrown.message)
        assertEquals(0, serverB.requestCount, "requests that reached the cleartext server")
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val OTHER_HOST = "127.0.0.1"
        const val NOT_PINNED = "request is not https to the pinned host"
    }
}
