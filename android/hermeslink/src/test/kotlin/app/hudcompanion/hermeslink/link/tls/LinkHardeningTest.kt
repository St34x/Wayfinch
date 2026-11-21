// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.lang.reflect.Modifier
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * T1.24i, the T1.24a and T1.24e gate round 2 lines on `tls/`: the trust manager type for F-1, one origin rule with
 * enrolment (non-canonical origins, numeric hosts, empty labels, user info, ports), and `connectTo` closed to callers.
 */
class LinkHardeningTest {
    private val fx = TlsFixture()

    private fun assertBadOrigin(origin: String) {
        assertNull(LinkUrl.derive(origin), origin)
        val trust = TrustLoad.Trusted(origin, listOf(fx.rootPin()))
        val inputs = LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity())
        assertEquals(LinkPlan.Refused(RefuseReason.BAD_ORIGIN), fx.assertNoAttempt(fx.planner().plan(inputs)), origin)
    }

    @Test
    fun `trust manager type for F-1 - a plain X509TrustManager is refused, an extended one is taken`() {
        val plain =
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        assertThrows<IllegalArgumentException> { LinkClientFactory(plain) }
        LinkClientFactory(fx.clientTrust.trustManager)
        LinkClientFactory(platformTrustManager())
    }

    @Test
    fun `non-canonical origins - percent-encoding and trailing whitespace are refused, an upper-case host derives`() {
        listOf("https://h%2Eexample.com", "https://h ").forEach { assertBadOrigin(it) }
        // A stored origin holds no line break (`TrustLoad.Trusted` refuses it, so the store reads Unreadable).
        assertNull(LinkUrl.derive("https://h\n"))
        assertEquals("wss://h.example.com:8443/ws", LinkUrl.derive("https://H.Example.COM:8443"))
        assertEquals("wss://h.example.com/ws", LinkUrl.derive("https://H.EXAMPLE.com/"))
    }

    @Test
    fun `one origin rule with enrolment - numeric hosts, empty labels, user info and odd ports are refused`() {
        val refused =
            listOf("https://2130706433", "https://127.1", "https://0x7f.1", "https://0177.0.0.1", "https://h.") +
                listOf("https://127.0.0.1.", "https://@h", "https://:@h", "https://h:", "https://h:0443", "https://h\\")
        refused.forEach { assertBadOrigin(it) }
        assertEquals(0, fx.dnsCalls.get(), "DNS lookups")
        assertEquals("wss://127.0.0.1:8443/ws", LinkUrl.derive("https://127.0.0.1:8443"), "control: a dotted quad")
        assertEquals("wss://h-1.example.com/ws", LinkUrl.derive("https://h-1.example.com:443"), "control: a name")
    }

    @Test
    fun `connectTo is private - the only way to a plan is plan() over the stored origin`() {
        val methods = LinkPlanner::class.java.declaredMethods.filter { it.name.startsWith("connectTo") }
        assertTrue(methods.isNotEmpty(), "positive control: no connectTo found")
        assertEquals(emptyList<String>(), methods.filterNot { Modifier.isPrivate(it.modifiers) }.map { it.toString() })
    }

    @Test
    fun `connectTo behind derive - a URL OkHttp refuses is BAD_ORIGIN, a token it refuses TOKEN_UNREADABLE`() {
        val connectTo = LinkPlanner::class.java.declaredMethods.single { it.name.startsWith("connectTo") }
        connectTo.isAccessible = true
        val trust = TrustLoad.Trusted("https://h", listOf(fx.rootPin()))
        val call = { url: String, token: Token ->
            connectTo.invoke(fx.planner(), url, trust, TokenLoad.Present(token), fx.identity())
        }
        assertEquals(LinkPlan.Refused(RefuseReason.BAD_ORIGIN), call("ftp://h/ws", fx.token))
        assertEquals(LinkPlan.Refused(RefuseReason.TOKEN_UNREADABLE), call("wss://h/ws", Token("planted\u0001token")))
        assertTrue(call("wss://h/ws", fx.token) is LinkPlan.Connect, "control: both steps pass")
        assertEquals(0, fx.dnsCalls.get(), "DNS lookups")
    }

    @Test
    fun `connectTo client step - a stored origin the client build refuses is TRUST_UNREADABLE`() {
        val connectTo = LinkPlanner::class.java.declaredMethods.single { it.name.startsWith("connectTo") }
        connectTo.isAccessible = true
        val call = { origin: String ->
            val trust = TrustLoad.Trusted(origin, listOf(fx.rootPin()))
            connectTo.invoke(fx.planner(), "wss://h/ws", trust, TokenLoad.Present(fx.token), fx.identity())
        }
        // No scheme: `LinkClientFactory.build` refuses it in `toHttpUrl` with IllegalArgumentException.
        assertEquals(LinkPlan.Refused(RefuseReason.TRUST_UNREADABLE), call("h"))
        assertTrue(call("https://h") is LinkPlan.Connect, "control: the same call with a readable origin")
        assertEquals(0, fx.dnsCalls.get(), "DNS lookups")
    }
}
