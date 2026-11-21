// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/**
 * T1.24h, item 10: `send` returns the `msg.in` id, and a numberless `error` `lane_forbidden` or
 * `lane_unrouted` whose `corr` is that id reaches `refusals`; another numberless code does not.
 */
class HermesLinkLaneTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    /** A server that welcomes and answers each `msg.in` with a numberless `error` [code] whose `corr` is its id. */
    private fun answerWith(code: String) {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    if ("\"type\":\"hello\"" in text) webSocket.send(Frames.welcome(1))
                    if ("\"type\":\"msg.in\"" in text) {
                        val id = checkNotNull(ID.find(text)).groupValues[1]
                        webSocket.send(HEAD + """"corr":"$id","type":"error","body":{"code":"$code","message":"x"}}""")
                    }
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

    @Test
    fun `send returns the msg_in id and lane_forbidden with that corr gives one refusal for it`() {
        answerWith("lane_forbidden")
        val id = checkNotNull(rig.link.send("hi"))
        val got = runBlocking { withTimeout(WAIT_MS) { rig.link.refusals.first() } }
        assertEquals(LaneRefusal(id, "lane_forbidden"), got)
    }

    @Test
    fun `lane_unrouted is a refusal too`() {
        answerWith("lane_unrouted")
        val id = checkNotNull(rig.link.send("hi"))
        val got = runBlocking { withTimeout(WAIT_MS) { rig.link.refusals.first() } }
        assertEquals(LaneRefusal(id, "lane_unrouted"), got)
    }

    @Test
    fun `another numberless error code gives no refusal`() {
        answerWith("unsupported_version")
        checkNotNull(rig.link.send("hi"))
        assertNull(runBlocking { withTimeoutOrNull(QUIET_MS) { rig.link.refusals.first() } })
    }

    private companion object {
        const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ1","ts":"2026-10-26T10:00:00Z","""
        val ID = Regex(""""id":"([0-9A-Z]{26})"""")
        const val WAIT_MS = 5000L
        const val WAIT_NS = 5_000_000_000L
        const val QUIET_MS = 1000L
        const val POLL_MS = 20L
    }
}
