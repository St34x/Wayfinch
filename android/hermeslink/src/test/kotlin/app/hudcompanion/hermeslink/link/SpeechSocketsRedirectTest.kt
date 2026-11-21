// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.tls.speechClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The speech socket follows no redirect: the host check reads only the grant's URL, so a 3xx on the upgrade must end
 * the stream, and the host the redirect names must get no request (no start message with the key, no audio).
 */
class SpeechSocketsRedirectTest {
    private val provider = MockWebServer()
    private val elsewhere = MockWebServer()
    private val closed = LinkedBlockingQueue<Int>()
    private val leaked = LinkedBlockingQueue<String>()
    private val listener =
        object : SpeechSocketListener {
            override fun frame(text: String) = Unit

            override fun closed(code: Int) {
                closed += code
            }
        }

    /** The redirect target's side of an upgrade: every text frame it got (the start message would carry the key). */
    private val target =
        object : WebSocketListener() {
            override fun onMessage(
                webSocket: WebSocket,
                text: String,
            ) {
                leaked += text
            }
        }
    private lateinit var trust: HandshakeCertificates

    @BeforeEach
    fun setUp() {
        val loopback = InetAddress.getByName("localhost")
        provider.start(loopback, 0)
        elsewhere.start(loopback, 0)
        val leaf =
            HeldCertificate
                .Builder()
                .addSubjectAlternativeName(provider.hostName)
                .build()
        val served = HandshakeCertificates.Builder().heldCertificate(leaf).build()
        provider.useHttps(served.sslSocketFactory(), false)
        elsewhere.useHttps(served.sslSocketFactory(), false)
        trust = HandshakeCertificates.Builder().addTrustedCertificate(leaf.certificate).build()
    }

    @AfterEach
    fun tearDown() {
        provider.shutdown()
        elsewhere.shutdown()
    }

    @Test
    fun `the speech client follows no redirect`() {
        val client = speechClient()
        assertFalse(client.followRedirects, "followRedirects")
        assertFalse(client.followSslRedirects, "followSslRedirects")
    }

    @Test
    fun `a redirect on the upgrade fails the stream and the redirect target gets no request`() {
        val location = "https://${elsewhere.hostName}:${elsewhere.port}$PATH"
        val client =
            speechClient()
                .newBuilder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .build()
        val sockets = SpeechSockets(client, speechHosts = setOf(provider.hostName), speechPort = provider.port)
        REDIRECTS.forEach { code ->
            provider.enqueue(MockResponse().setResponseCode(code).setHeader("Location", location))
            elsewhere.enqueue(MockResponse().withWebSocketUpgrade(target))
            val socket = sockets.open("wss://${provider.hostName}:${provider.port}$PATH", "k", "{}", listener)
            assertNotNull(socket, "the declared host is asked")
            assertEquals(code, closed.poll(WAIT_SECONDS, TimeUnit.SECONDS), "the upgrade answer $code ends the stream")
            socket?.cancel()
        }
        assertEquals(REDIRECTS.size, provider.requestCount, "one request per stream, no retry")
        assertEquals(0, elsewhere.requestCount, "a redirect was followed to another host")
        assertEquals(emptyList<String>(), leaked.toList(), "the start message reached another host")
        client.dispatcher.executorService.shutdown()
    }

    private companion object {
        const val PATH = "/transcribe-websocket"
        const val WAIT_SECONDS = 5L
        val REDIRECTS = listOf(301, 302, 303, 307, 308)
    }
}
