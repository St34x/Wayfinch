// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.LinkSend
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/**
 * The link side of the per-agent chat against a fake server speaking the protocol-level-2 schema: `hello.protocol`
 * 2, `msg.in` to a chosen lane on every part, a lane outside `welcome.lanes` refused before any frame, the
 * `welcome.agents` names, and each `msg.out` handed on with its envelope id, time and lane.
 */
class HermesLinkChatLaneTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val received = CopyOnWriteArrayList<String>()

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    /** A server that welcomes with lanes assistant and lab (and their agents), then sends [after] frames. */
    private fun serve(vararg after: String) {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    received += text
                    if ("\"type\":\"hello\"" in text) {
                        webSocket.send(WELCOME)
                        after.forEach { webSocket.send(it) }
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

    private fun msgIns(count: Int): List<String> {
        val until = System.nanoTime() + WAIT_NS

        fun sent() = received.filter { "\"type\":\"msg.in\"" in it }
        while (sent().size < count && System.nanoTime() < until) Thread.sleep(POLL_MS)
        return sent()
    }

    @Test
    fun `the hello says protocol 4 and the welcome agents reach the agents flow`() {
        serve()
        assertTrue(received.first().contains("\"protocol\":4"), "hello asks for protocol level 4")
        val agents = runBlocking { withTimeout(WAIT_MS) { rig.link.agents.first { it.lanes.isNotEmpty() } } }
        assertEquals(LinkAgents(listOf("assistant", "lab"), mapOf("assistant" to "assistant", "lab" to "lab")), agents)
    }

    @Test
    fun `a text to lab carries lane lab on every part, a home text carries none`() {
        serve()
        val long = "x".repeat(5000)
        val sent = rig.link.send(long, "lab")
        assertTrue(sent is LinkSend.Sent)
        val parts = msgIns(3)
        assertEquals(3, parts.size, "5000 bytes go as three parts")
        assertTrue(parts.all { "\"lane\":\"lab\"" in it }, "every part carries the lane")
        assertTrue(rig.link.send("home", null) is LinkSend.Sent)
        assertTrue(msgIns(4).last().let { "\"lane\"" !in it }, "no lane: the server's home lane")
    }

    @Test
    fun `a lane not in welcome_lanes is refused before any frame leaves`() {
        serve()
        assertEquals(LinkSend.LaneNotEnrolled, rig.link.send("to gamma", "gamma"))
        assertTrue(rig.link.send("check", "assistant") is LinkSend.Sent)
        val ins = msgIns(1)
        Thread.sleep(QUIET_MS)
        assertEquals(1, received.count { "\"type\":\"msg.in\"" in it })
        assertTrue("to gamma" !in ins.joinToString(), "the refused text never left")
    }

    @Test
    fun `before any welcome a lane send is not connected and sends nothing`() {
        assertEquals(LinkSend.NotConnected, rig.link.send("early", "lab"))
        assertEquals(LinkAgents(), rig.link.agents.value)
    }

    @Test
    fun `each msg_out is handed on with its envelope id, time, lane and agent`() {
        serve(MSG_OUT)
        val reply = runBlocking { withTimeout(WAIT_MS) { rig.link.replies.first() } }
        assertEquals("01JABCDEFGHJKMNPQRSTVWXYZ7", reply.id)
        assertEquals("2026-11-15T10:00:00Z", reply.ts)
        assertEquals("lab", reply.lane)
        assertEquals("lab", reply.body.agent)
        assertTrue("planted" !in reply.toString(), "toString never shows the text")
    }

    @Test
    fun `a send with file ids carries them as attachments and the text may be empty`() {
        serve()
        assertTrue(rig.link.send("", "lab", listOf(FILE_A, FILE_B)) is LinkSend.Sent)
        val frame = msgIns(1).single()
        assertTrue("\"attachments\":[{\"fileId\":\"$FILE_A\"},{\"fileId\":\"$FILE_B\"}]" in frame, frame)
        assertTrue("\"text\":\"\"" in frame, frame)
        assertTrue(rig.link.send("plain", "lab") is LinkSend.Sent)
        assertTrue("attachments" !in msgIns(2).last(), "no files, no attachments key")
    }

    private companion object {
        const val FILE_A = "01JDZQ7A1B2C3D4E5F6G7H8J9K"
        const val FILE_B = "01JDZQ7A1B2C3D4E5F6G7H8J9M"
        const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ1","ts":"2026-11-15T10:00:00Z","""
        const val WELCOME =
            HEAD + """"type":"welcome","body":{"deviceId":"work-1","serverTime":"2026-11-15T10:00:00Z",""" +
                """"lanes":["assistant","lab"],"limits":{"maxFrame":65536,"maxAudioSec":30},"resumeFrom":1,""" +
                """"agents":[{"lane":"assistant","profile":"assistant"},{"lane":"lab","profile":"lab"}]}}"""
        const val MSG_OUT =
            """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ7","ts":"2026-11-15T10:00:00Z","seq":1,"type":"msg.out",""" +
                """"body":{"kind":"answer","text":"planted answer","chatId":"glasses:lab",""" +
                """"final":true,"agent":"lab"}}"""
        const val WAIT_MS = 5000L
        const val WAIT_NS = 5_000_000_000L
        const val QUIET_MS = 300L
        const val POLL_MS = 20L
    }
}
