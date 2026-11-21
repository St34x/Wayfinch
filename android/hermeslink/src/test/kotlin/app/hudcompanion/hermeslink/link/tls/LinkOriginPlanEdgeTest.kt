// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

/**
 * An origin that [LinkUrl] derives a link for must also be one the planner can pin: the pinner is built from the host
 * OkHttp reads in the stored origin, the socket goes to the host of the derived URL, and the two must be the same
 * (else the pins would not apply to the host the token is sent to).
 */
class LinkOriginPlanEdgeTest {
    private val fx = TlsFixture()

    @AfterEach
    fun stop() = fx.server.shutdown()

    private fun plan(origin: String): LinkPlan {
        val trust = TrustLoad.Trusted(origin, listOf(fx.rootPin()))
        return fx.planner().plan(LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity()))
    }

    @Test
    fun `the host OkHttp pins is the host the derived URL connects to, for every accepted spelling`() {
        val accepted =
            listOf("https://H.Example.COM", "https://h.example.com:8443/", "https://1.2.3.4", "https://a.1b") +
                listOf("https://1.2.3.4a", "https://xn--bcher-kva.example", "https://XN--BCHER-KVA.EXAMPLE") +
                listOf("https://a--b.c", "https://0a", "https://${"a".repeat(LABEL)}.example:65535")
        accepted.forEach { origin ->
            val derived = checkNotNull(LinkUrl.derive(origin)) { origin }
            val result = plan(origin)
            assertTrue(result is LinkPlan.Connect, "$origin -> $result")
            val pinned = origin.toHttpUrl().host
            assertEquals(pinned, (result as LinkPlan.Connect).request.url.host, origin)
            assertEquals(pinned, derived.replace("wss://", "https://").toHttpUrl().host, origin)
        }
        assertEquals(0, fx.dnsCalls.get(), "planning looks nothing up")
    }

    @Test
    fun `a punycode label OkHttp cannot read is a refusal, never an exception`() {
        listOf("xn--", "xn--a", "xn--.example", "xn--${"z".repeat(LABEL - 5)}.example", "a.xn--").forEach { host ->
            val result = plan("https://$host")
            val refusals = setOf(RefuseReason.BAD_ORIGIN, RefuseReason.TRUST_UNREADABLE)
            val refused = result is LinkPlan.Refused && result.reason in refusals
            assertTrue(result is LinkPlan.Connect || refused, "$host -> $result")
        }
        assertEquals(0, fx.dnsCalls.get(), "planning looks nothing up")
    }

    @Test
    fun `an upper-case stored host still meets the pins - an unrelated root is refused`() {
        fx.serve(signer = fx.unrelatedRoot)
        fx.server.enqueue(MockResponse())
        val origin = fx.origin(fx.server).replace("localhost", "LOCALHOST")
        assertTrue("LOCALHOST" in origin, "fixture: the server host name is localhost: $origin")
        val connect = plan(origin) as LinkPlan.Connect
        assertThrows<IOException> {
            connect.client
                .newCall(connect.request)
                .execute()
                .close()
        }
        assertEquals(0, fx.server.requestCount)
    }

    @Test
    fun `control - an upper-case stored host with the right pin connects`() {
        fx.serve()
        fx.server.enqueue(MockResponse())
        val connect = plan(fx.origin(fx.server).replace("localhost", "LOCALHOST")) as LinkPlan.Connect
        connect.client
            .newCall(connect.request)
            .execute()
            .use { assertEquals(200, it.code) }
        assertEquals(1, fx.server.requestCount)
    }

    private companion object {
        const val LABEL = 63
    }
}
