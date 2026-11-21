// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HandshakeCertificates
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The host rule of the enrol client without a network: which (origin, host) pairs of a hand-built payload are
 * sendable, and which request URLs `exchange` refuses on the client of one host. Nothing here opens a socket: a
 * refused pair throws or gives `NotSent` before any lookup, and a sendable pair is only judged by `unsendable` and
 * `client()`.
 */
class EnrolClientHostRuleTest {
    private val lines = CopyOnWriteArrayList<String>()
    private val enrol =
        EnrolClient(
            EnrolAnswerLog { lines += it },
            HandshakeCertificates.Builder().build().trustManager,
            Duration.ofSeconds(WAIT_S),
        )
    private val key =
        EnrolmentKey(
            "hermeslink-id-test",
            KeyLevel.SOFTWARE,
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(EC_BITS) }
                .generateKeyPair(),
        )
    private val pin = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { SEVEN })

    private class Row(
        val origin: String,
        val host: String,
        val refusal: String?,
    ) {
        override fun toString() = "origin <$origin> host <$host>"
    }

    private fun payload(row: Row) = EnrolmentPayload.Parsed(row.origin, row.host, CODE, listOf(pin))

    private fun ok(
        origin: String,
        host: String,
    ) = Row(origin, host, null)

    private fun bad(
        origin: String,
        host: String,
    ) = Row(origin, host, "BAD_ORIGIN")

    @Test
    fun `a host that is exactly the origin's host is sendable, with a port, an IPv4 literal or an xn-- label`() {
        val rows =
            listOf(
                ok("https://enrol.example", "enrol.example"),
                ok("https://enrol.example:8443", "enrol.example"),
                ok("https://ENROL.Example:1", "ENROL.Example"),
                ok("https://192.0.2.7:443", "192.0.2.7"),
                ok("https://xn--bcher-kva.example", "xn--bcher-kva.example"),
            )
        rows.forEach { assertEquals(null, unsendable(payload(it)), "$it") }
    }

    @Test
    fun `a host that differs from the origin's host in case, dot, port or brackets is BAD_ORIGIN`() {
        val rows =
            listOf(
                bad("https://enrol.example", "ENROL.example"),
                bad("https://ENROL.example", "enrol.example"),
                bad("https://enrol.example", "enrol.example."),
                bad("https://enrol.example:8443", "enrol.example:8443"),
                bad("https://enrol.example", "enrol.example:443"),
                bad("https://enrol.example", "[enrol.example]"),
                bad("https://enrol.example", "user@enrol.example"),
                bad("https://enrol.example", " enrol.example"),
                bad("https://enrol.example", "enrol.example\n"),
                bad("https://enrol.example", ""),
                bad("https://enrol.example", "evil.example"),
                bad("https://enrol.example", "enrol.example.evil.example"),
                bad("https://enrol.example", "xn--enrol-9ua.example"),
                bad("https://192.0.2.7", "192.0.2.07"),
            )
        rows.forEach { assertEquals(it.refusal, unsendable(payload(it)), "$it") }
    }

    @Test
    fun `an origin with user info, a fragment, a query, IPv6, a trailing dot or the wrong scheme is BAD_ORIGIN`() {
        val rows =
            listOf(
                bad("https://user@enrol.example", "enrol.example"),
                bad("https://user:pw@enrol.example", "user:pw@enrol.example"),
                bad("https://enrol.example#frag", "enrol.example"),
                bad("https://enrol.example?x=1", "enrol.example"),
                bad("https://enrol.example/x", "enrol.example"),
                bad("https://[::1]", "[::1]"),
                bad("https://[::1]", "::1"),
                bad("https://[::1]:8443", "::1"),
                bad("https://enrol.example.", "enrol.example."),
                bad("https://enrol.example.:443", "enrol.example."),
                bad("http://enrol.example", "enrol.example"),
                bad("HTTPS://enrol.example", "enrol.example"),
                bad("https://enrol.example:0", "enrol.example"),
                bad("https://enrol.example:65536", "enrol.example"),
                bad("https://enrol.example:", "enrol.example"),
                bad(" https://enrol.example", "enrol.example"),
                bad("https://enrol.example ", "enrol.example"),
            )
        rows.forEach { assertEquals(it.refusal, unsendable(payload(it)), "$it") }
    }

    @Test
    fun `client builds only for a pair unsendable passes, and a refused pair is NotSent with one fixed line`() {
        val rows =
            listOf(ok("https://enrol.example:8443", "enrol.example"), bad("https://enrol.example", "ENROL.example"))
        val built = rows.map { runCatching { enrol.client(payload(it)) }.isSuccess }
        assertEquals(listOf(true, false), built)
        val refused = payload(rows[1])
        val request = checkNotNull(enrol.prepare(refused, key))
        assertEquals(EnrolOutcome.NotSent("BAD_ORIGIN"), enrol.send(refused, request))
        assertEquals(listOf("enrol_send refused reason=BAD_ORIGIN"), lines.toList())
    }

    @Test
    fun `exchange on the client of one host refuses every other host spelling, port aside, before any call`() {
        val client = enrol.client(payload(ok("https://enrol.example:8443", "enrol.example")))
        val urls =
            listOf(
                "https://enrol.example./enroll",
                "https://sub.enrol.example/enroll",
                "https://enrol.example.evil.example/enroll",
                "https://evil.example/enroll",
                "https://enrol.example@evil.example/enroll",
                "https://evil.example@evil.example:8443/enroll",
                "https://[::1]/enroll",
                "https://127.0.0.1/enroll",
                "https://enrol/enroll",
                "http://enrol.example/enroll",
                "http://enrol.example:8443/enroll",
                "http://evil.example/enroll",
            )
        urls.forEach { url ->
            val thrown = assertThrows(IllegalStateException::class.java, { enrol.exchange(client, post(url)) }, url)
            assertEquals("request is not https to the pinned host", thrown.message, url)
        }
        assertEquals(emptyList<String>(), lines.toList(), "a refused pair logs nothing and opens no call")
    }

    @Test
    fun `exchange refuses a client whose pinner names two hosts or a wildcard, even for a host it names`() {
        val two =
            OkHttpClient
                .Builder()
                .certificatePinner(
                    CertificatePinner
                        .Builder()
                        .add("enrol.example", pin)
                        .add("other.example", pin)
                        .build(),
                ).build()
        val wildcard =
            OkHttpClient
                .Builder()
                .certificatePinner(CertificatePinner.Builder().add("*.enrol.example", pin).build())
                .build()
        val cases = listOf(two to "https://enrol.example/enroll", wildcard to "https://a.enrol.example/enroll")
        cases.forEach { (client, url) ->
            assertThrows(IllegalStateException::class.java, { enrol.exchange(client, post(url)) }, url)
        }
    }

    private fun post(url: String): Request =
        Request
            .Builder()
            .url(url)
            .post("{}".toRequestBody())
            .build()

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val WAIT_S = 20L
        const val EC_BITS = 256
        const val PIN_BYTES = 32
        const val SEVEN: Byte = 7
    }
}
