// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * WEATHER-PHONE through the facade over the TLS MockWebServer: `weather.request` {lat, lon} goes out on the live link
 * and the answer whose `corr` is its id comes back (`weather.current`, `weather.unavailable`); an answer with another
 * `corr` is dropped; no link answers `offline` at once with nothing sent; a lost connection answers `offline`; no
 * weather frame reaches `messages`.
 */
class HermesLinkWeatherTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val received = CopyOnWriteArrayList<String>()
    private val answers = LinkedBlockingQueue<WeatherAnswer>()

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    private fun serve(answer: (WebSocket, String) -> Unit = { _, _ -> }) {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    received += text
                    if ("\"type\":\"hello\"" in text) webSocket.send(Frames.welcome(1))
                    if ("\"type\":\"weather.request\"" in text) answer(webSocket, idOf(text))
                }

                override fun onClosing(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    webSocket.close(code, null)
                }
            }
        rig.tls.server.enqueue(MockResponse().withWebSocketUpgrade(listener))
        rig.link.start()
        val until = System.nanoTime() + WAIT_NS
        while (!rig.link.state.value.connected && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertTrue(rig.link.state.value.connected, "welcomed")
    }

    private fun ask(): WeatherAnswer? {
        rig.link.weather.request(LAT, LON) { answers += it }
        return answers.poll(WAIT_S, TimeUnit.SECONDS)
    }

    @Test
    fun `one weather_request with lat and lon goes out and only the answer with its corr is taken`() {
        serve { ws, id ->
            ws.send(current(OTHER_ID, -1.5))
            ws.send(current(id, -3.4))
        }
        val answer = ask() as WeatherAnswer.Current
        assertEquals(-3.4, answer.body.temp_c)
        assertEquals(61L, answer.body.wmo_code)
        val sent = received.single { "\"type\":\"weather.request\"" in it }
        assertTrue("\"body\":{\"lat\":48.86,\"lon\":2.35}" in sent, sent)
        val until = System.nanoTime() + WAIT_NS
        while ("link: weather dropped" !in rig.logLines && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertTrue("link: weather dropped" in rig.logLines, rig.logLines.toString())
        assertTrue(rig.logLines.none { "48.86" in it || "2.35" in it }, "no place in the link log")
    }

    @Test
    fun `weather_unavailable rate over the wire is Unavailable rate`() {
        serve { ws, id -> ws.send(unavailable(id, "rate")) }
        assertEquals(WeatherAnswer.Unavailable("rate"), ask())
    }

    @Test
    fun `no link answers offline at once and the server sees nothing`() {
        rig.link.weather.request(LAT, LON) { answers += it }
        assertEquals(WeatherAnswer.Unavailable("offline"), answers.poll(FAST_MS, TimeUnit.MILLISECONDS))
        assertEquals(0, rig.tls.server.requestCount)
    }

    @Test
    fun `a connection lost while the request waits answers offline`() {
        serve { ws, _ -> ws.close(CLOSE_ERROR, null) }
        assertEquals(WeatherAnswer.Unavailable("offline"), ask())
    }

    private companion object {
        const val LAT = 48.86
        const val LON = 2.35
        const val OTHER_ID = "01HZZZZZZZZZZZZZZZZZZZZ901"
        const val CLOSE_ERROR = 1011
        const val FAST_MS = 500L
        const val WAIT_S = 5L
        const val WAIT_NS = 5_000_000_000L
        const val POLL_MS = 20L
        const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ3","ts":"2026-11-16T10:00:00Z","""

        fun idOf(text: String): String = checkNotNull(VoiceFixture.ID.find(text)).groupValues[1]

        fun current(
            corr: String,
            tempC: Double,
        ): String =
            HEAD + """"corr":"$corr","type":"weather.current","body":{"temp_c":$tempC,"wmo_code":61,""" +
                """"is_day":true,"min_c":-5.0,"max_c":1.0,"fetched_at":"2026-11-16T09:45:00Z"}}"""

        fun unavailable(
            corr: String,
            reason: String,
        ): String = HEAD + """"corr":"$corr","type":"weather.unavailable","body":{"reason":"$reason"}}"""
    }
}
