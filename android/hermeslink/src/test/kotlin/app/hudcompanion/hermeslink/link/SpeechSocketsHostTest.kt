// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.tls.speechClient
import app.hudcompanion.protocol.generated.VoiceTokenBody
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** T1.455 (B-51): the phone opens the speech socket only to the hosts it declares, whatever the grant says. */
class SpeechSocketsHostTest {
    private val quiet =
        object : SpeechSocketListener {
            override fun frame(text: String) = Unit

            override fun closed(code: Int) = Unit
        }
    private val server = MockWebServer().apply { start() }

    /** Every request goes to the loopback server as its proxy: no test, and no broken check, reaches a real host. */
    private val client =
        OkHttpClient
            .Builder()
            .proxy(server.toProxyAddress())
            .callTimeout(2, TimeUnit.SECONDS)
            .build()
    private val regions =
        listOf("stt-rt.soniox.com", "stt-rt.eu.soniox.com", "stt-rt.jp.soniox.com", "stt-rt.in.soniox.com")
    private val traced = mutableListOf<String>()

    @AfterEach
    fun tearDown() {
        server.shutdown()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `the declared hosts are the four regional real-time stream hosts and nothing else`() {
        assertEquals(regions.toSet(), SpeechSockets.SPEECH_HOSTS)
        assertTrue(java.net.URI(VoiceFixture.ENDPOINT).host in SpeechSockets.SPEECH_HOSTS)
    }

    @Test
    fun `each of the four regional hosts is opened`() {
        val sockets = SpeechSockets(client)
        regions.forEach { host ->
            val socket = sockets.open("wss://$host/transcribe-websocket", "k", "{}", quiet)
            assertNotNull(socket, "$host must open")
            socket?.cancel()
        }
    }

    @Test
    fun `a declared host also opens with the OkHttp ping interval on, an undeclared one never`() {
        val sockets = SpeechSockets(client).apply { pingMs = { 5_000 } }
        regions.forEach { host ->
            val socket = sockets.open("wss://$host/transcribe-websocket", "k", "{}", quiet)
            assertNotNull(socket, "$host must open with a ping interval")
            socket?.cancel()
        }
        assertNull(sockets.open("wss://evil.example.com/transcribe-websocket", "k", "{}", quiet))
    }

    @Test
    fun `the factory ping client pings at the setting and shares the dispatcher, ping 0 is the client itself`() {
        val pinged = speechClient(5_000, client)
        assertEquals(5_000, pinged.pingIntervalMillis)
        assertEquals(client.followRedirects, pinged.followRedirects, "the redirect rule of the client it came from")
        assertFalse(speechClient(5_000, speechClient()).followRedirects, "the speech client's no-redirect rule stays")
        assertSame(client.dispatcher, pinged.dispatcher)
        assertSame(client.connectionPool, pinged.connectionPool)
        assertSame(client, speechClient(0, client))
    }

    @Test
    fun `lookalikes of each regional host are refused before any request is made`() {
        assertRefused(
            regions.flatMap { host ->
                listOf(
                    "wss://$host.evil.example.com/x",
                    "wss://x.$host/x",
                    "wss://evil.example.com/$host",
                    "wss://user@$host/x",
                    "ws://$host/x",
                    "wss://${host.uppercase()}/x",
                )
            },
        )
    }

    @Test
    fun `another vendor host, an unknown region, an address or a malformed string is refused`() {
        assertRefused(
            listOf(
                "wss://evil.example.com/transcribe-websocket",
                "wss://api.soniox.com/x",
                "wss://api.eu.soniox.com/x",
                "wss://tts-rt.soniox.com/x",
                "wss://stt-rt.uk.soniox.com/transcribe-websocket",
                "wss://127.0.0.1/x",
                "wss://[::1]/x",
                "",
                "wss://",
                "wss:// stt-rt.soniox.com/x",
                "stt-rt.soniox.com",
            ),
        )
    }

    @Test
    fun `a trailing dot, a punycode host, a padded port, a percent form, a dot segment or a fragment is refused`() {
        val forms =
            regions.flatMap { host ->
                listOf(
                    "wss://$host.$PATH",
                    "wss://$host:0443$PATH",
                    "wss://${host.replace(".", "%2e")}$PATH",
                    "wss://$host/%2e%2e$PATH",
                    "wss://$host/x/..$PATH",
                    "wss://$host/../transcribe-websocket",
                    "wss://$host$PATH#frag",
                    "wss://$host$PATH/../transcribe-websocket",
                )
            }
        val punycode =
            listOf(
                "wss://xn--stt-rt-soniox-com-8kc$PATH",
                "wss://stt-rt.xn--sonix-0ra.com$PATH",
                "wss://xn--stt-rt.soniox.com$PATH",
            )
        assertRefused(forms + punycode)
    }

    @Test
    fun `a declared host is opened`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val local = SpeechSockets(client, speechHosts = setOf(server.hostName), speechPort = server.port)
        val socket = local.open("wss://${server.hostName}:${server.port}/transcribe-websocket", "k", "{}", quiet)
        assertNotNull(socket, "the declared host must open")
        socket?.cancel()
    }

    @Test
    fun `the request goes to the grant's endpoint for each regional host, port 443 implicit or written`() {
        val asked = LinkedBlockingQueue<HttpUrl>()
        val recording =
            client
                .newBuilder()
                .addInterceptor(
                    Interceptor { chain ->
                        asked += chain.request().url
                        throw IOException("no network in this test")
                    },
                ).build()
        val sockets = SpeechSockets(recording, trace = { traced += it })
        val endpoints = regions.map { "wss://$it/transcribe-websocket" } + "wss://stt-rt.eu.soniox.com:443$PATH"
        endpoints.forEach { endpoint ->
            assertNotNull(sockets.open(endpoint, "k", "{}", quiet), endpoint)
            val url = asked.poll(2, TimeUnit.SECONDS)
            assertEquals(java.net.URI(endpoint).host, url?.host, endpoint)
            assertEquals(443, url?.port, endpoint)
            assertEquals(PATH, url?.encodedPath, endpoint)
        }
        assertEquals(emptyList<String>(), traced)
    }

    @Test
    fun `the installed plugin's grant is opened unchanged`() {
        val grant = (VoiceFixture.grant(VoiceFixture.id(1), null).body as VoiceTokenBody).grant
        assertEquals("wss://stt-rt.eu.soniox.com/transcribe-websocket", grant?.endpoint)
        val socket = SpeechSockets(client).open(grant?.endpoint.orEmpty(), "k", "{}", quiet)
        assertNotNull(socket, "the installed plugin's EU endpoint must open")
        socket?.cancel()
    }

    @Test
    fun `another scheme, port, path or a query on a declared host is refused with one trace line`() {
        val cases =
            listOf(
                "wss://stt-rt.soniox.com.evil$PATH" to "stt-rt.soniox.com.evil",
                "http://stt-rt.soniox.com$PATH" to "stt-rt.soniox.com",
                "https://stt-rt.eu.soniox.com$PATH" to "stt-rt.eu.soniox.com",
                "ws://stt-rt.eu.soniox.com$PATH" to "stt-rt.eu.soniox.com",
                "wss://stt-rt.soniox.com:8443$PATH" to "stt-rt.soniox.com",
                "wss://stt-rt.eu.soniox.com:80$PATH" to "stt-rt.eu.soniox.com",
                "wss://stt-rt.soniox.com/x" to "stt-rt.soniox.com",
                "wss://stt-rt.eu.soniox.com$PATH/" to "stt-rt.eu.soniox.com",
                "wss://stt-rt.eu.soniox.com/" to "stt-rt.eu.soniox.com",
                "wss://stt-rt.eu.soniox.com" to "stt-rt.eu.soniox.com",
                "wss://stt-rt.eu.soniox.com$PATH?x=1" to "stt-rt.eu.soniox.com",
                "wss://user@stt-rt.eu.soniox.com$PATH" to "stt-rt.eu.soniox.com",
                "wss://STT-RT.EU.SONIOX.COM$PATH" to "stt-rt.eu.soniox.com",
                "not a url" to "none",
            )
        assertRefused(cases.map { it.first }, SpeechSockets(client, trace = { traced += it }))
        val loopback = "speech: endpoint rejected host=${server.hostName}"
        assertEquals(listOf(loopback) + cases.map { "speech: endpoint rejected host=${it.second}" }, traced)
    }

    @Test
    fun `a refused endpoint's trace names the host OkHttp would dial, read by OkHttp's own parser alone`() {
        val cases =
            listOf(
                "wss://stt-rt.soniox.com\\@evil.example$PATH" to "stt-rt.soniox.com",
                "wss://evil.example\\@stt-rt.soniox.com$PATH" to "evil.example",
                "wss://Stt-Rt.Soniox.Com:8443$PATH" to "stt-rt.soniox.com",
                "wss://evil%0a.example$PATH" to "none",
            )
        assertRefused(cases.map { it.first }, SpeechSockets(client, trace = { traced += it }))
        assertEquals(cases.map { "speech: endpoint rejected host=${it.second}" }, traced.drop(1))
        val code = File(sourceRoot, "SpeechSockets.kt").readText()
        assertFalse(code.contains("java.net.URI") || code.contains("URI("), "a second URL parser in SpeechSockets.kt")
    }

    private fun assertRefused(
        endpoints: List<String>,
        sockets: SpeechSockets = SpeechSockets(client),
    ) {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val refused = listOf("wss://${server.hostName}:${server.port}/x") + endpoints // first: on loopback only
        refused.forEach { assertNull(sockets.open(it, "k", "{}", quiet), it) }
        assertEquals(0, server.requestCount, "a refused endpoint reached the network")
    }
}

private const val PATH = "/transcribe-websocket"

/** The main sources of this package (the Gradle test task runs in the module directory). */
private val sourceRoot = File("src/main/kotlin/app/hudcompanion/hermeslink/link")
