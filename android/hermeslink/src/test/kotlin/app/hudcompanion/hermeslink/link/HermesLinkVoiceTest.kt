// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.protocol.generated.MsgInStt
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import app.hudcompanion.protocol.generated.VoiceTokenRefusedReason
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * T1.445 through the facade over the TLS MockWebServer: `requestGrant` on a live link (the server answers as
 * `voice_session.py`: same `sessionId`, `corr` = the request id), mismatches ignored, `Offline` with nothing sent,
 * `Timeout` and the late grant dropped, the `4403` close `Revoked`, and `sendSpoken`'s `msg.in` (origin, `stt`).
 */
class HermesLinkVoiceTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val received = CopyOnWriteArrayList<String>()

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    /** A server that welcomes, keeps each text frame and answers each `voice.session` with [answer]. */
    private fun serve(answer: (WebSocket, String, String) -> Unit = { _, _, _ -> }) {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    received += text
                    if ("\"type\":\"hello\"" in text) webSocket.send(Frames.welcome(1))
                    if ("\"type\":\"voice.session\"" in text) answer(webSocket, sessionIdOf(text), idOf(text))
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

    private fun request(wait: Duration = VOICE_GRANT_TIMEOUT): Pair<VoiceGrantResult, Long> {
        val start = System.nanoTime()
        val result = runBlocking { rig.link.voice.requestGrant(VoiceSessionOrigin.WAKE, wait = wait) }
        return result to (System.nanoTime() - start) / NS_PER_MS
    }

    private fun voiceSessions() = received.filter { "\"type\":\"voice.session\"" in it }

    @Test
    fun `a live link sends one voice_session and takes only the voice_token with its sessionId and corr`() {
        serve { ws, sid, id ->
            ws.send(VoiceFixture.grantText(VoiceFixture.id(OTHER), id))
            ws.send(VoiceFixture.grantText(sid, VoiceFixture.id(OTHER)))
            ws.send(VoiceFixture.grantText(sid, id))
        }
        val (result, _) = request()
        val grant = (result as VoiceGrantResult.Granted).grant
        val sent = voiceSessions().single()
        assertEquals(sessionIdOf(sent), grant.sessionId)
        assertTrue("\"origin\":\"wake\"" in sent, sent)
        assertEquals(VoiceFixture.TOKEN, grant.takeToken())
        assertEquals(2, rig.logLines.count { it == "link: voice dropped" }, rig.logLines.toString())
        assertTrue(rig.logLines.none { VoiceFixture.TOKEN in it }, "the token in a log line")
        assertNull(runBlocking { withTimeoutOrNull(QUIET_MS) { rig.link.messages.first() } }, "never in messages")
    }

    @Test
    fun `refused cap_reached over the wire is Refused CAP_REACHED`() {
        serve { ws, sid, id -> ws.send(VoiceFixture.refusedText(sid, id, "cap_reached")) }
        assertEquals(VoiceGrantResult.Refused(VoiceTokenRefusedReason.CAP_REACHED), request().first)
    }

    @Test
    fun `the link not connected is Offline at once and the server sees nothing`() {
        val (result, ms) = request()
        assertEquals(VoiceGrantResult.Offline, result)
        assertTrue(ms < FAST_MS, "$ms ms")
        assertEquals(0, rig.tls.server.requestCount)
    }

    @Test
    fun `no answer within the request's 1_5 s wait is Timeout and the late grant is dropped`() {
        serve { ws, sid, id ->
            thread(isDaemon = true) {
                Thread.sleep(LATE_MS)
                ws.send(VoiceFixture.grantText(sid, id))
            }
        }
        val (result, ms) = request(Duration.ofMillis(TIMEOUT_MS))
        assertEquals(VoiceGrantResult.Timeout, result)
        assertTrue(ms in TIMEOUT_MS until LATE_MS, "$ms ms")
        val until = System.nanoTime() + WAIT_NS
        while ("link: voice dropped" !in rig.logLines && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertTrue("link: voice dropped" in rig.logLines, rig.logLines.toString())
        assertTrue(rig.logLines.none { VoiceFixture.TOKEN in it })
    }

    @Test
    fun `with the default wait a grant that comes after 2_5 s over the wire is Granted`() {
        serve { ws, sid, id ->
            thread(isDaemon = true) {
                Thread.sleep(LATE_MS)
                ws.send(VoiceFixture.grantText(sid, id))
            }
        }
        val (result, ms) = request()
        val grant = (result as VoiceGrantResult.Granted).grant
        assertTrue(ms >= LATE_MS, "$ms ms")
        assertEquals(VoiceFixture.TOKEN, grant.takeToken())
    }

    @Test
    fun `the 4403 close while the request waits is Revoked and nothing is sent after it`() {
        serve { ws, _, _ -> ws.close(CLOSE_REVOKED, null) }
        assertEquals(VoiceGrantResult.Revoked, request().first)
        rig.waitForState(LinkState.REVOKED)
        assertEquals(VoiceGrantResult.Revoked, request().first)
        assertEquals(1, voiceSessions().size)
    }

    @Test
    fun `a revocation run while the request waits is Revoked, not Offline`() {
        serve { _, _, _ -> thread(isDaemon = true) { rig.wiring.sequence.onSignal(true) } }
        assertEquals(VoiceGrantResult.Revoked, request().first)
        assertEquals(VoiceGrantResult.Revoked, request().first)
        assertEquals(1, voiceSessions().size, "nothing sent after it")
    }

    @Test
    fun `a connection lost while the request waits is Offline before the timeout`() {
        serve { ws, _, _ -> ws.close(CLOSE_ERROR, null) }
        val (result, ms) = request()
        assertEquals(VoiceGrantResult.Offline, result)
        assertTrue(ms < TIMEOUT_MS, "$ms ms")
    }

    @Test
    fun `sendSpoken sends msg_in with origin wake and stt on the live link only`() {
        val stt = MsgInStt(VoiceFixture.id(1), "soniox", AUDIO_MS)
        assertNull(rig.link.sendSpoken("Привет", VoiceSessionOrigin.WAKE, stt), "link down: null, nothing queued")
        serve()
        val id = checkNotNull(rig.link.sendSpoken("Привет", VoiceSessionOrigin.WAKE, stt))
        val until = System.nanoTime() + WAIT_NS
        while (received.none { "\"msg.in\"" in it } && System.nanoTime() < until) Thread.sleep(POLL_MS)
        val sent = received.single { "\"type\":\"msg.in\"" in it }
        assertEquals(id, idOf(sent))
        assertTrue("\"origin\":\"wake\"" in sent, sent)
        val block = """"stt":{"sessionId":"${VoiceFixture.id(1)}","provider":"soniox","audioMs":$AUDIO_MS}"""
        assertTrue(block in sent, sent)
        assertEquals(1, received.count { "\"type\":\"msg.in\"" in it }, "one msg.in, no replay")
    }

    private companion object {
        const val OTHER = 901
        const val CLOSE_REVOKED = 4403
        const val CLOSE_ERROR = 1011
        const val AUDIO_MS = 1200L
        const val TIMEOUT_MS = 1_500L
        const val LATE_MS = 2_500L
        const val FAST_MS = 500L
        const val QUIET_MS = 300L
        const val WAIT_NS = 5_000_000_000L
        const val NS_PER_MS = 1_000_000L
        const val POLL_MS = 20L

        fun idOf(text: String): String = checkNotNull(VoiceFixture.ID.find(text)).groupValues[1]

        fun sessionIdOf(text: String): String = checkNotNull(VoiceFixture.SESSION_ID.find(text)).groupValues[1]
    }
}
