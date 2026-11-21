// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * T1.393 (ARC-2, matrix E06/E09-E13/E85, acceptance S0-6): the pure classifier. One row per failure class, the
 * states that speak for themselves name no class, and the cause chain is read by exception type only.
 */
class FailureClassifierTest {
    private val validated = LinkNetwork.VALIDATED
    private val offline = LinkNetwork.NONE

    @Test
    fun `one row per class - the event and the network view name exactly one hop`() {
        val table =
            listOf(
                Row("airplane mode", LinkEvent.Lost, LinkNetwork.NONE, LinkHop.NO_NETWORK),
                Row("unknown host while offline", dns(), LinkNetwork.NONE, LinkHop.NO_NETWORK),
                Row("portal", LinkEvent.Lost, LinkNetwork.PORTAL, LinkHop.PORTAL),
                Row("portal intercepting TLS", unverified(), LinkNetwork.PORTAL, LinkHop.PORTAL),
                Row("dns", dns(), validated, LinkHop.DNS),
                Row("eof, reset, 444", LinkEvent.Lost, validated, LinkHop.UNREACHABLE),
                Row("unverified", unverified(), validated, LinkHop.UNVERIFIED),
                Row("busy 429", upgrade(HTTP_TOO_MANY), validated, LinkHop.BUSY),
                Row("busy 503", upgrade(HTTP_UNAVAILABLE, retryAfter = "5"), validated, LinkHop.BUSY),
                Row("elsewhere", LinkEvent.Closed(CLOSE_REPLACED), validated, LinkHop.ELSEWHERE),
                Row("unmarked 403", upgrade(HTTP_FORBIDDEN, MARKED, "text/plain"), validated, LinkHop.DENIED),
                Row("server error", upgrade(HTTP_SERVER_ERROR), validated, LinkHop.UNREACHABLE),
                Row("a server close is an answer", LinkEvent.Closed(CLOSE_ERROR), offline, LinkHop.UNREACHABLE),
            ) + OTHER_CLOSES.map { Row("close $it", LinkEvent.Closed(it), validated, LinkHop.UNREACHABLE) }
        table.forEach { assertEquals(it.hop, LinkCodes.hop(it.event, it.network), it.name) }
        assertEquals(LinkHop.entries.toSet(), table.map { it.hop }.toSet(), "every class has a row")
    }

    @Test
    fun `the states that speak for themselves name no hop on any network`() {
        val own =
            listOf(
                LinkEvent.Closed(CLOSE_REVOKED),
                upgrade(HTTP_FORBIDDEN, MARKED),
                upgrade(HTTP_UNAUTHORIZED),
                LinkEvent.Closed(CLOSE_UNAUTHORIZED),
                LinkEvent.Closed(CLOSE_UNSUPPORTED),
                LinkEvent.Closed(CLOSE_SUPERSEDED),
            )
        own.forEach { event -> LinkNetwork.entries.forEach { assertNull(LinkCodes.hop(event, it), "$event on $it") } }
    }

    @Test
    fun `the cause chain's types name DNS or unverified, everything else is unreachable, messages are never read`() {
        val table =
            listOf(
                UnknownHostException("server.example") to LinkHop.DNS,
                IOException("wrapped", UnknownHostException()) to LinkHop.DNS,
                SSLPeerUnverifiedException("Certificate pinning failure!") to LinkHop.UNVERIFIED,
                SSLHandshakeException("PKIX").apply { initCause(CertificateException("path")) } to LinkHop.UNVERIFIED,
                handshake(CertPathValidatorException("expired")) to LinkHop.UNVERIFIED,
                CertificateException() to LinkHop.UNVERIFIED,
                SSLHandshakeException("Received fatal alert: protocol_version") to LinkHop.UNREACHABLE,
                IOException("unknown host, certificate, pin") to LinkHop.UNREACHABLE,
                SocketTimeoutException() to LinkHop.UNREACHABLE,
                ConnectException("Connection refused") to LinkHop.UNREACHABLE,
                EOFException("\\n not found") to LinkHop.UNREACHABLE,
            )
        table.forEach { (cause, hop) -> assertEquals(hop, LinkEvents.hopOf(cause), "$cause") }
    }

    @Test
    fun `a failure with no response is Unreached for a named hop and Lost for every other cause`() {
        assertEquals(LinkEvent.Unreached(LinkHop.DNS), LinkEvents.failure(UnknownHostException(), null))
        assertEquals(LinkEvent.Unreached(LinkHop.UNVERIFIED), LinkEvents.failure(SSLPeerUnverifiedException("x"), null))
        assertEquals(LinkEvent.Lost, LinkEvents.failure(IOException("reset"), null))
        assertEquals(LinkEvent.Lost, LinkEvents.failure(SSLHandshakeException("protocol_version"), null))
    }

    @Test
    fun `a cyclic or very long cause chain ends the walk`() {
        val a = IOException("a")
        val b = IOException("b", a)
        a.initCause(b)
        assertEquals(LinkHop.UNREACHABLE, LinkEvents.hopOf(a))
        val deep = (1..DEEP).fold<Int, Throwable>(UnknownHostException()) { cause, _ -> IOException(cause) }
        assertEquals(LinkHop.UNREACHABLE, LinkEvents.hopOf(deep), "read past the bound")
        val near = (1..NEAR).fold<Int, Throwable>(UnknownHostException()) { cause, _ -> IOException(cause) }
        assertEquals(LinkHop.DNS, LinkEvents.hopOf(near))
    }

    private fun dns() = LinkEvent.Unreached(LinkHop.DNS)

    private fun handshake(cause: Throwable) = SSLHandshakeException("handshake").apply { initCause(cause) }

    private fun unverified() = LinkEvent.Unreached(LinkHop.UNVERIFIED)

    private data class Row(
        val name: String,
        val event: LinkEvent,
        val network: LinkNetwork,
        val hop: LinkHop,
    )

    private companion object {
        val OTHER_CLOSES = listOf(1000, 1001, 1008, 1009, 1011, 1012, 1013)
        const val CLOSE_ERROR = 1011
        const val CLOSE_REVOKED = 4403
        const val CLOSE_UNAUTHORIZED = 4401
        const val CLOSE_UNSUPPORTED = 4400
        const val CLOSE_REPLACED = 4409
        const val CLOSE_SUPERSEDED = 4410
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY = 429
        const val HTTP_SERVER_ERROR = 500
        const val HTTP_UNAVAILABLE = 503
        const val DEEP = 40
        const val NEAR = 3
    }
}
