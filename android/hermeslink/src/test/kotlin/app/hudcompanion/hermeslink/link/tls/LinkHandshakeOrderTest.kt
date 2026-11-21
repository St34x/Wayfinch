// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import okhttp3.WebSocketListener
import okhttp3.tls.HandshakeCertificates
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.Closeable
import java.net.InetAddress
import java.security.cert.Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Security F-1 of the T1.24a gate: the device certificate goes only to a server whose certificate names the stored
 * host. A raw TLS server records what the client sent, also when the client refuses the server afterwards.
 */
class LinkHandshakeOrderTest {
    private val fx = TlsFixture()

    private fun clientCertsSeenBy(leafHost: String): List<Certificate> =
        RawTlsServer(fx.serverCerts(leafHost)).use { raw ->
            val connect = planFor(raw)
            runCatching {
                connect.client
                    .newCall(connect.request)
                    .execute()
                    .close()
            }
            raw.clientCerts()
        }

    /** The same over the link's real path, `newWebSocket` (the call above is `newCall`). */
    private fun clientCertsSeenByWebSocket(leafHost: String): List<Certificate> =
        RawTlsServer(fx.serverCerts(leafHost)).use { raw ->
            val connect = planFor(raw)
            val socket = connect.client.newWebSocket(connect.request, object : WebSocketListener() {})
            try {
                raw.clientCerts()
            } finally {
                socket.cancel()
            }
        }

    private fun planFor(raw: RawTlsServer): LinkPlan.Connect {
        val trust = TrustLoad.Trusted("https://localhost:${raw.port}", listOf(fx.rootPin()))
        return fx.planner().plan(LinkInputs(trust, TokenLoad.Present(fx.token), fx.identity())) as LinkPlan.Connect
    }

    @Test
    fun `F-1 a server whose certificate names another host never sees the device certificate`() {
        // The leaf chains to the pinned root, so only the host check refuses it: inside the handshake, before the
        // client's Certificate message (endpoint identification), not after it (OkHttp's hostname verifier).
        assertEquals(emptyList<Certificate>(), clientCertsSeenBy("wrong.invalid"))
    }

    @Test
    fun `F-1 control - the server for the stored host sees the device certificate`() {
        assertEquals(listOf(fx.deviceLeaf.certificate), clientCertsSeenBy("localhost"))
    }

    @Test
    fun `F-1 over newWebSocket - a server whose certificate names another host never sees the device certificate`() {
        assertEquals(emptyList<Certificate>(), clientCertsSeenByWebSocket("wrong.invalid"))
    }

    @Test
    fun `F-1 over newWebSocket control - the server for the stored host sees the device certificate`() {
        assertEquals(listOf(fx.deviceLeaf.certificate), clientCertsSeenByWebSocket("localhost"))
    }
}

/** A bare TLS 1.3 server on localhost that asks for a client certificate and records the first handshake's one. */
class RawTlsServer(
    certs: HandshakeCertificates,
) : Closeable {
    private val listener =
        certs
            .sslContext()
            .serverSocketFactory
            .createServerSocket(0, BACKLOG, InetAddress.getByName("localhost")) as SSLServerSocket
    private val seen = CompletableFuture<List<Certificate>>()

    val port: Int get() = listener.localPort

    init {
        listener.wantClientAuth = true
        thread(isDaemon = true, name = "raw-tls") { acceptAll() }
    }

    /** The client certificates of the first connection; empty when the handshake failed or the client sent none. */
    fun clientCerts(): List<Certificate> = seen.get(WAIT_SECONDS, TimeUnit.SECONDS)

    override fun close() = listener.close()

    private fun acceptAll() {
        while (!listener.isClosed) {
            val socket = runCatching { listener.accept() as SSLSocket }.getOrNull() ?: return
            socket.use { serve(it) }
        }
    }

    private fun serve(socket: SSLSocket) {
        val certs =
            runCatching {
                socket.startHandshake()
                socket.session.peerCertificates.toList()
            }.getOrDefault(emptyList())
        seen.complete(certs)
        runCatching { answer(socket) }
    }

    /** Reads the request head and answers `200` with no body, so a connecting client ends at once. */
    private fun answer(socket: SSLSocket) {
        val reader = socket.inputStream.bufferedReader()
        do {
            val line = reader.readLine()
        } while (!line.isNullOrEmpty())
        socket.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        socket.outputStream.flush()
    }

    private companion object {
        const val BACKLOG = 4
        const val WAIT_SECONDS = 5L
    }
}
