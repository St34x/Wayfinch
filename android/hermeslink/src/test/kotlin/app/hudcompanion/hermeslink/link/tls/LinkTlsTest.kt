// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** T1.24a over a MockWebServer: SAT-PL-50, 51, 52, 53, 55 and the link half of SAT-PL-26. */
class LinkTlsTest {
    private val fx = TlsFixture()
    private val server = fx.server

    @AfterEach
    fun stop() = server.shutdown()

    private fun connect(plan: LinkPlan): Int {
        val connect = plan as LinkPlan.Connect
        return connect.client
            .newCall(connect.request)
            .execute()
            .use { it.code }
    }

    /** SAT-PL-53 over the real upgrade: the HTTP code the WebSocket opened or failed with (-1: no response). */
    private fun upgrade(plan: LinkPlan): Int {
        val connect = plan as LinkPlan.Connect
        val code = CompletableFuture<Int>()
        val listener =
            object : WebSocketListener() {
                override fun onOpen(
                    webSocket: WebSocket,
                    response: Response,
                ) {
                    code.complete(response.code)
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    code.complete(response?.code ?: -1)
                }
            }
        val socket = connect.client.newWebSocket(connect.request, listener)
        return try {
            code.get(UPGRADE_SECONDS, TimeUnit.SECONDS)
        } finally {
            socket.cancel()
        }
    }

    @Test
    fun `SAT-PL-50 key manager offers our alias only when the issuers name the device CA`() {
        val km = fx.keyManager()
        val ours = arrayOf(fx.deviceCa.certificate.subjectX500Principal)
        val other = arrayOf(fx.otherDeviceCa.certificate.subjectX500Principal)
        assertEquals("wf-identity-test", km.chooseClientAlias(arrayOf("EC"), ours, null))
        assertNull(km.chooseClientAlias(arrayOf("EC"), other, null))
        assertNull(km.chooseClientAlias(arrayOf("EC"), null, null))
        assertNull(km.chooseEngineClientAlias(arrayOf("EC"), other, null))
        assertNull(km.getClientAliases("EC", other))
        assertNull(km.chooseServerAlias("EC", ours, null))
    }

    @Test
    fun `SAT-PL-50 the server asking for the device CA gets our cert`() {
        fx.serve()
        server.enqueue(MockResponse())
        assertEquals(200, connect(fx.planner().plan(fx.inputs(server))))
        val peers = fx.taken().handshake?.peerCertificates
        assertEquals(listOf(fx.deviceLeaf.certificate), peers)
    }

    @Test
    fun `SAT-PL-50 a server asking for an unrelated issuer gets no client cert`() {
        fx.serve(clientCa = fx.otherDeviceCa)
        server.enqueue(MockResponse())
        assertEquals(200, connect(fx.planner().plan(fx.inputs(server))))
        val handshake = fx.taken().handshake
        assertEquals(0, handshake?.peerCertificates?.size)
    }

    @Test
    fun `SAT-PL-51 a chain whose root only is pinned connects`() {
        fx.serve()
        server.enqueue(MockResponse())
        assertEquals(200, connect(fx.planner().plan(fx.inputs(server))))
        // Positive control of the zero-attempt checks (SAT-PL-26, 55): the counters see a real attempt.
        assertTrue(fx.dnsCalls.get() >= 1, "DNS lookups")
        assertTrue(fx.socketCalls.get() >= 1, "sockets")
    }

    @Test
    fun `SAT-PL-51 an unrelated root is refused although the trust manager accepts it`() {
        fx.serve(signer = fx.unrelatedRoot)
        server.enqueue(MockResponse())
        assertThrows<IOException> { connect(fx.planner().plan(fx.inputs(server))) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `SAT-PL-51 a hostname mismatch is refused`() {
        fx.serve(san = "wrong.invalid")
        server.enqueue(MockResponse())
        assertThrows<IOException> { connect(fx.planner().plan(fx.inputs(server))) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `SAT-PL-52 a TLS 1_2-only server is refused`() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(MockResponse())
        assertThrows<IOException> { connect(fx.planner().plan(fx.inputs(server))) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `SAT-PL-52 control - the same TLS 1_2 server accepts a client that allows TLS 1_2`() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(MockResponse())
        val tm = fx.clientTrust.trustManager
        val loose = OkHttpClient.Builder().sslSocketFactory(fx.clientTrust.sslSocketFactory(), tm).build()
        val request = (fx.planner().plan(fx.inputs(server)) as LinkPlan.Connect).request
        assertEquals(200, loose.newCall(request).execute().use { it.code })
    }

    @Test
    fun `SAT-PL-52 the spec allows TLS 1_3 only`() {
        assertEquals(listOf(okhttp3.TlsVersion.TLS_1_3), LINK_CONNECTION_SPEC.tlsVersions)
    }

    @Test
    fun `SAT-PL-53 the upgrade goes to the ws path with no query and one Authorization header`() {
        fx.serve()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        assertEquals(SWITCHING_PROTOCOLS, upgrade(fx.planner().plan(fx.inputs(server))))
        val recorded = fx.taken()
        assertEquals("/ws", recorded.path)
        assertEquals(null, recorded.requestUrl?.query)
        assertEquals(listOf("Bearer ${fx.token.value}"), recorded.headers.values("Authorization"))
        assertEquals("websocket", recorded.getHeader("Upgrade"))
    }

    @Test
    fun `SAT-PL-53 a 3xx answer to the upgrade is not followed`() {
        fx.serve()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "${fx.origin(server)}/elsewhere"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        assertEquals(302, upgrade(fx.planner().plan(fx.inputs(server))))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `SAT-PL-53 a stored http origin is refused before DNS`() {
        server.start()
        val trust = TrustLoad.Trusted("http://${server.hostName}:${server.port}", listOf(fx.rootPin()))
        val inputs = LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity())
        assertEquals(LinkPlan.Refused(RefuseReason.BAD_ORIGIN), fx.assertNoAttempt(fx.planner().plan(inputs)))
    }

    @Test
    fun `SAT-PL-55 at notAfter no attempt is made and the plan is re-enrol`() {
        fx.serve()
        server.enqueue(MockResponse())
        val notAfter = fx.notAfter
        assertEquals(LinkPlan.Reenrol, fx.assertNoAttempt(fx.planner(now = notAfter).plan(fx.inputs(server))))
        val later = fx.planner(now = notAfter.plusSeconds(1)).plan(fx.inputs(server))
        assertEquals(LinkPlan.Reenrol, fx.assertNoAttempt(later))
    }

    @Test
    fun `SAT-PL-55 control - one second before notAfter the link connects`() {
        fx.serve()
        server.enqueue(MockResponse())
        val before = fx.notAfter.minus(Duration.ofSeconds(1))
        assertEquals(200, connect(fx.planner(now = before).plan(fx.inputs(server))))
    }
}

private const val SWITCHING_PROTOCOLS = 101
private const val UPGRADE_SECONDS = 5L
