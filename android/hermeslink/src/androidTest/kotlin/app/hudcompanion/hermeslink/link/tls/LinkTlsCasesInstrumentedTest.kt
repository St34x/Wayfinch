// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture.Companion.HOST
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * T1.24h item 10 (iii): the cases of the unit test `LinkTlsTest` (T1.24a; SAT-PL-50, 51, 52, 53, 55 and the link half
 * of SAT-PL-26) once on the emulator, over Conscrypt instead of the JVM's SunJSSE. Same fixture shapes, same names.
 */
@RunWith(AndroidJUnit4::class)
class LinkTlsCasesInstrumentedTest {
    private val fx = DeviceTlsFixture()
    private val server = fx.server

    @After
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
    fun sat50KeyManagerOffersOurAliasOnlyWhenTheIssuersNameTheDeviceCa() {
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
    fun sat50TheServerAskingForTheDeviceCaGetsOurCert() {
        fx.serve()
        server.enqueue(MockResponse())
        assertEquals(OK, connect(fx.planner().plan(fx.inputs())))
        assertEquals(listOf(fx.deviceLeaf.certificate), fx.taken().handshake?.peerCertificates)
    }

    @Test
    fun sat50AServerAskingForAnUnrelatedIssuerGetsNoClientCert() {
        fx.serve(clientCa = fx.otherDeviceCa)
        server.enqueue(MockResponse())
        assertEquals(OK, connect(fx.planner().plan(fx.inputs())))
        val handshake = fx.taken().handshake
        assertEquals(0, handshake?.peerCertificates?.size)
    }

    @Test
    fun sat51AChainWhoseRootOnlyIsPinnedConnects() {
        fx.serve()
        server.enqueue(MockResponse())
        assertEquals(OK, connect(fx.planner().plan(fx.inputs())))
        // Positive control of the zero-attempt checks (SAT-PL-26, 55): the counters see a real attempt.
        assertTrue("DNS lookups", fx.dnsCalls.get() >= 1)
        assertTrue("sockets", fx.socketCalls.get() >= 1)
    }

    @Test
    fun sat51AnUnrelatedRootIsRefusedAlthoughTheTrustManagerAcceptsIt() {
        fx.serve(signer = fx.unrelatedRoot)
        server.enqueue(MockResponse())
        assertThrows(IOException::class.java) { connect(fx.planner().plan(fx.inputs())) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun sat51AHostnameMismatchIsRefused() {
        fx.serve(san = "wrong.invalid")
        server.enqueue(MockResponse())
        assertThrows(IOException::class.java) { connect(fx.planner().plan(fx.inputs())) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun sat52ATls12OnlyServerIsRefused() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(MockResponse())
        assertThrows(IOException::class.java) { connect(fx.planner().plan(fx.inputs())) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun sat52ControlTheSameTls12ServerAcceptsAClientThatAllowsTls12() {
        fx.serve(protocols = arrayOf("TLSv1.2"))
        server.enqueue(MockResponse())
        val tm = fx.clientTrust.trustManager
        val loose = OkHttpClient.Builder().sslSocketFactory(fx.clientTrust.sslSocketFactory(), tm).build()
        val request = (fx.planner().plan(fx.inputs()) as LinkPlan.Connect).request
        assertEquals(OK, loose.newCall(request).execute().use { it.code })
    }

    @Test
    fun sat52TheSpecAllowsTls13Only() {
        assertEquals(listOf(okhttp3.TlsVersion.TLS_1_3), LINK_CONNECTION_SPEC.tlsVersions)
    }

    @Test
    fun sat53TheUpgradeGoesToTheWsPathWithNoQueryAndOneAuthorizationHeader() {
        fx.serve()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        assertEquals(SWITCHING_PROTOCOLS, upgrade(fx.planner().plan(fx.inputs())))
        val recorded = fx.taken()
        assertEquals("/ws", recorded.path)
        assertEquals(null, recorded.requestUrl?.query)
        assertEquals(listOf("Bearer ${fx.token.value}"), recorded.headers.values("Authorization"))
        assertEquals("websocket", recorded.getHeader("Upgrade"))
    }

    @Test
    fun sat53A3xxAnswerToTheUpgradeIsNotFollowed() {
        fx.serve()
        server.enqueue(MockResponse().setResponseCode(FOUND).addHeader("Location", "${fx.origin()}/elsewhere"))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        assertEquals(FOUND, upgrade(fx.planner().plan(fx.inputs())))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun sat53AStoredHttpOriginIsRefusedBeforeDns() {
        server.start()
        val trust = TrustLoad.Trusted("http://$HOST:${server.port}", listOf(fx.rootPin()))
        val inputs = LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity())
        assertEquals(LinkPlan.Refused(RefuseReason.BAD_ORIGIN), fx.assertNoAttempt(fx.planner().plan(inputs)))
    }

    @Test
    fun sat55AtNotAfterNoAttemptIsMadeAndThePlanIsReenrol() {
        fx.serve()
        server.enqueue(MockResponse())
        val notAfter = fx.notAfter
        assertEquals(LinkPlan.Reenrol, fx.assertNoAttempt(fx.planner(now = notAfter).plan(fx.inputs())))
        val later = fx.planner(now = notAfter.plusSeconds(1)).plan(fx.inputs())
        assertEquals(LinkPlan.Reenrol, fx.assertNoAttempt(later))
    }

    @Test
    fun sat55ControlOneSecondBeforeNotAfterTheLinkConnects() {
        fx.serve()
        server.enqueue(MockResponse())
        val before = fx.notAfter.minus(Duration.ofSeconds(1))
        assertEquals(OK, connect(fx.planner(now = before).plan(fx.inputs())))
    }

    private companion object {
        const val OK = 200
        const val FOUND = 302
        const val SWITCHING_PROTOCOLS = 101
        const val UPGRADE_SECONDS = 5L
    }
}
