// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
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
import java.security.Principal
import java.security.cert.Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Edge and failure paths of the T1.24a gate: a stored value OkHttp refuses is a [LinkPlan.Refused] with no DNS lookup
 * and no socket (security F-2), a redirect on the WebSocket upgrade is not followed (SAT-PL-53), and what the device
 * certificate is shown to (security F-1).
 */
class LinkEdgeCasesTest {
    private val fx = TlsFixture()
    private val server = fx.server

    @AfterEach
    fun stop() = server.shutdown()

    private fun planWith(
        origin: String = "https://h",
        pins: List<String> = listOf(fx.rootPin()),
        token: Token = fx.token,
    ): LinkPlan {
        val inputs = LinkInputs(TrustLoad.Trusted(origin, pins), TokenLoad.Present(token), fx.identity())
        return fx.planner().plan(inputs)
    }

    private fun assertRefused(
        reason: RefuseReason,
        plan: LinkPlan,
        what: String,
    ) = assertEquals(LinkPlan.Refused(reason), fx.assertNoAttempt(plan), what)

    private fun send(plan: LinkPlan.Connect) {
        plan.client
            .newCall(plan.request)
            .execute()
            .close()
    }

    /** The code the WebSocket upgrade failed with (-1: no response); the upgrade never succeeds in these tests. */
    private fun upgradeCode(plan: LinkPlan): Int {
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
            code.get(WAIT_SECONDS, TimeUnit.SECONDS)
        } finally {
            socket.cancel()
        }
    }

    /** Redirects [status] to [scheme]://same host, then would upgrade: a followed redirect is a second request. */
    private fun redirectThenUpgrade(
        fixture: TlsFixture,
        status: Int,
        scheme: String,
    ) {
        fixture.serve()
        val location = "$scheme://${fixture.server.hostName}:${fixture.server.port}/elsewhere"
        fixture.server.enqueue(MockResponse().setResponseCode(status).addHeader("Location", location))
        fixture.server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
    }

    @Test
    fun `every bracketed IPv6 origin form is refused as a bad origin, not thrown`() {
        val origins = listOf("https://[2001:db8::1]:443", "https://[fe80::1%25eth0]", "https://[::1")
        origins.forEach {
            assertNull(LinkUrl.derive(it), it)
            assertRefused(RefuseReason.BAD_ORIGIN, planWith(origin = it), it)
        }
    }

    @Test
    fun `an IPv4-mapped IPv6 origin is refused, not rewritten to its IPv4 address`() {
        // OkHttp would canonicalise the mapped form to 127.0.0.1 (security S-2): the raw '[' refuses it first.
        listOf("https://[::ffff:127.0.0.1]:8443", "https://[0:0:0:0:0:ffff:7f00:1]").forEach {
            assertNull(LinkUrl.derive(it), it)
            assertRefused(RefuseReason.BAD_ORIGIN, planWith(origin = it), it)
        }
    }

    @Test
    fun `one undecodable pin among good ones never makes a trust record`() {
        listOf("sha256/!!!", "sha256/****").forEach {
            assertThrows<IllegalArgumentException>(it) { TrustLoad.Trusted("https://h", listOf(fx.rootPin(), it)) }
            assertThrows<IllegalArgumentException>(it) { TrustLoad.Trusted("https://h", listOf(it, fx.rootPin())) }
        }
    }

    @Test
    fun `a token outside printable ASCII is refused as unreadable whatever the offending character`() {
        val tokens = listOf("with\u007fdel", "line\nbreak", "ret\rurn", "caf\u00e9", "a\r\nX-Evil: 1", "nul\u0000byte")
        tokens.forEach {
            assertRefused(RefuseReason.TOKEN_UNREADABLE, planWith(token = Token(it)), it.length.toString())
        }
    }

    @Test
    fun `a token of the whole printable ASCII range plans a connection and builds one header`() {
        val printable = (' '..'~').joinToString("")
        val plan = planWith(token = Token(printable)) as LinkPlan.Connect
        assertEquals(listOf("Bearer $printable"), plan.request.headers.values("Authorization"))
    }

    @Test
    fun `a well-formed pin that matches no certificate lets no request through`() {
        fx.serve()
        server.enqueue(MockResponse())
        val plan = fx.planner().plan(fx.inputs(server, pins = listOf("sha256/" + "A".repeat(PIN_BASE64) + "=")))
        val connect = plan as LinkPlan.Connect
        assertThrows<IOException> { send(connect) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `any 3xx answer to the upgrade is refused and the Location is never requested`() {
        listOf(301, 302, 303, 307, 308).forEach { status ->
            val local = TlsFixture()
            try {
                redirectThenUpgrade(local, status, "https")
                assertEquals(status, upgradeCode(local.planner().plan(local.inputs(local.server))), "status $status")
                assertEquals(1, local.server.requestCount, "requests after $status")
            } finally {
                local.server.shutdown()
            }
        }
    }

    @Test
    fun `an upgrade redirect to a cleartext http location is not followed`() {
        redirectThenUpgrade(fx, 307, "http")
        assertEquals(307, upgradeCode(fx.planner().plan(fx.inputs(server))))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `key manager offers nothing to an empty issuer list, a foreign principal type or an RSA-only request`() {
        val km = fx.keyManager()
        val ours = fx.deviceCa.certificate.subjectX500Principal
        val lookalike =
            object : Principal {
                override fun getName(): String = ours.name

                override fun equals(other: Any?): Boolean = other is Principal && other.name == ours.name

                override fun hashCode(): Int = ours.hashCode()
            }
        assertNull(km.chooseClientAlias(arrayOf("EC"), emptyArray(), null))
        assertNull(km.chooseClientAlias(arrayOf("EC"), arrayOf<Principal>(lookalike), null))
        assertNull(km.chooseClientAlias(arrayOf("RSA"), arrayOf(ours), null))
        assertEquals("wf-identity-test", km.chooseClientAlias(null, arrayOf(ours), null))
    }

    /**
     * The residual of security F-1: the pins are checked after the handshake, so a server for the stored host whose
     * chain ends in a root the platform trusts but the pins do not name still sees the device certificate. The request
     * is refused all the same. If the pin check ever moves into the handshake, turn this test around.
     */
    @Test
    fun `residual - an unpinned but trusted root for the stored host sees the device certificate, then is refused`() {
        val (seen, refused) = unpinnedServerSees()
        assertEquals(listOf(fx.deviceLeaf.certificate), seen)
        assertTrue(refused, "the pinner refuses the connection")
    }

    private fun unpinnedServerSees(): Pair<List<Certificate>, Boolean> =
        RawTlsServer(fx.serverCerts("localhost", signer = fx.unrelatedRoot)).use { raw ->
            val trust = TrustLoad.Trusted("https://localhost:${raw.port}", listOf(fx.rootPin()))
            val inputs = LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity())
            val plan = fx.planner().plan(inputs) as LinkPlan.Connect
            val refused = runCatching { send(plan) }.isFailure
            raw.clientCerts() to refused
        }
}

private const val WAIT_SECONDS = 5L
private const val PIN_BASE64 = 43
