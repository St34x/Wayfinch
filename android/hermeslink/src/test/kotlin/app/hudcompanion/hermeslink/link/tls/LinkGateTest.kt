// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File

/**
 * URL derivation (2026-10-17 note), the link half of SAT-PL-26 (no usable store state, no attempt) and security F-2
 * (a stored value OkHttp refuses gives a refusal, not an exception).
 */
class LinkGateTest {
    private val fx = TlsFixture()
    private val server = fx.server

    @AfterEach
    fun stop() = server.shutdown()

    @Test
    fun `derivation table`() {
        assertEquals("wss://h/ws", LinkUrl.derive("https://h"))
        assertEquals("wss://h:8443/ws", LinkUrl.derive("https://h:8443/"))
        assertEquals("wss://h/ws", LinkUrl.derive("https://h:443"))
        val refused =
            listOf("http://h", "https://h/x", "https://h?q=1", "https://h#f", "https://u@h", "wss://h", "h", "") +
                listOf("https://[::1]", "https://[::1]:8443") +
                listOf("https://[::ffff:127.0.0.1]", "https://[::ffff:127.0.0.1]:8443") +
                listOf("https://[0:0:0:0:0:ffff:7f00:1]", "https://[0:0:0:0:0:ffff:7f00:1]:8443")
        refused.forEach { assertNull(LinkUrl.derive(it), it) }
    }

    @Test
    fun `derivation table refuses percent-encoded and non-ASCII origins as a bad origin, no connection`() {
        // OkHttp decodes these hosts before canonicalising; the decoded mapped forms would become 127.0.0.1.
        val refused =
            listOf("https://%3A%3Affff%3A7f00%3A1", "https://%5B%3A%3Affff%3A7f00%3A1%5D", "https://%5B::1%5D") +
                listOf("https://%3A%3A1", "https://%3A%3Affff%3A127.0.0.1", "https://h%2Eexample.com") +
                listOf("https://\uFF11\uFF12\uFF17\uFF0E\uFF10\uFF0E\uFF10\uFF0E\uFF11") +
                listOf("https://\uFF3B\uFF1A\uFF1A1\uFF3D", "https://h:\uFF18\uFF14\uFF14\uFF13", "https://h\u00E9") +
                listOf("https://h ", " https://h", "https://h\t")
        fx.serve()
        refused.forEach {
            assertNull(LinkUrl.derive(it), it)
            val trust = TrustLoad.Trusted(it, listOf(fx.rootPin()))
            assertRefused(LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity()), RefuseReason.BAD_ORIGIN)
        }
        assertEquals(0, server.requestCount, "no connection")
    }

    @Test
    fun `the plugin's documented public_url equals the derivation of its origin`() {
        // Read from deploy/examples/config.example.yaml (path from hermeslink/build.gradle.kts), not a copy of it.
        val path = checkNotNull(System.getProperty("link.configExample")) { "link.configExample is not set" }
        val publicUrl = PUBLIC_URL.findAll(File(path).readText()).single().groupValues[1]
        // HttpUrl parses http(s) only; the derivation must give back the documented `wss` form exactly.
        val url = publicUrl.replaceFirst("wss://", "https://").toHttpUrl()
        val port = if (url.port == HttpUrl.defaultPort("https")) "" else ":${url.port}"
        assertEquals(publicUrl, LinkUrl.derive("https://${url.host}$port"))
    }

    private fun assertRefused(
        inputs: LinkInputs,
        reason: RefuseReason,
    ) {
        assertEquals(LinkPlan.Refused(reason), fx.assertNoAttempt(fx.planner().plan(inputs)))
    }

    @Test
    fun `SAT-PL-26 trust Missing or Unreadable makes no attempt`() {
        fx.serve()
        server.enqueue(MockResponse())
        val token = TokenLoad.Present(fx.token)
        assertRefused(LinkInputs(TrustLoad.Missing, token, fx.identity()), RefuseReason.TRUST_MISSING)
        assertRefused(LinkInputs(TrustLoad.Unreadable, token, fx.identity()), RefuseReason.TRUST_UNREADABLE)
    }

    @Test
    fun `SAT-PL-26 token Missing or Unreadable makes no attempt`() {
        fx.serve()
        server.enqueue(MockResponse())
        val trust = fx.inputs(server).trust
        assertRefused(LinkInputs(trust, TokenLoad.Missing, fx.identity()), RefuseReason.TOKEN_MISSING)
        assertRefused(LinkInputs(trust, TokenLoad.Unreadable, fx.identity()), RefuseReason.TOKEN_UNREADABLE)
    }

    @Test
    fun `SAT-PL-26 no installed identity alias makes no attempt`() {
        fx.serve()
        server.enqueue(MockResponse())
        val ok = fx.inputs(server)
        assertRefused(LinkInputs(ok.trust, ok.token, null), RefuseReason.NO_IDENTITY)
    }

    @Test
    fun `F-2 an IPv6 origin is refused, not thrown`() {
        val trust = TrustLoad.Trusted("https://[::1]:8443", listOf(fx.rootPin()))
        assertRefused(LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity()), RefuseReason.BAD_ORIGIN)
    }

    @Test
    fun `F-2 a pin OkHttp cannot decode never reaches the planner - the trusted record refuses it`() {
        assertThrows<IllegalArgumentException> { TrustLoad.Trusted("https://h", listOf("sha256/!!!")) }
        val inputs = LinkInputs(TrustLoad.Unreadable, TokenLoad.Present(fx.token), fx.identity())
        assertRefused(inputs, RefuseReason.TRUST_UNREADABLE)
    }

    @Test
    fun `F-2 a token with a control character is refused, not thrown`() {
        val trust = TrustLoad.Trusted("https://h", listOf(fx.rootPin()))
        val token = TokenLoad.Present(Token("planted\u0001token"))
        assertRefused(LinkInputs(trust, token, fx.identity()), RefuseReason.TOKEN_UNREADABLE)
    }
}

private val PUBLIC_URL = Regex("""^\s*public_url:\s*(\S+)\s*(#.*)?$""", RegexOption.MULTILINE)
