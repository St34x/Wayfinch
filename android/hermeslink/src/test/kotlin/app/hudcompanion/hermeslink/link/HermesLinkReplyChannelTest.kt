// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import okhttp3.WebSocket
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Protocol level 3 through the facade over the TLS MockWebServer (JVM, fake server): the `hello` says level 3; the
 * server's `reply.channel` after the `welcome` becomes the live state and the value changes only on the server's
 * confirming `reply.channel`; a server that never sends `reply.channel` leaves it unavailable and no set leaves; a lost
 * link keeps the last value, not live, and the next connection's `reply.channel` shows the server's value. The set's
 * wire text and its refusal by id are proved on the session (`SessionCoreReplyChannelTest`).
 */
class HermesLinkReplyChannelTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val answers = LinkedBlockingQueue<ReplyChannelAnswer>()
    private val server = AtomicReference<WebSocket>()

    /** Runs [body] and closes the rig afterwards, also when an assertion fails. */
    private fun running(body: () -> Unit) {
        try {
            body()
        } finally {
            rig.close()
        }
    }

    private fun until(check: () -> Boolean): Boolean {
        val end = System.nanoTime() + WAIT_NS
        while (!check() && System.nanoTime() < end) Thread.sleep(POLL_MS)
        return check()
    }

    private fun welcomedWith(current: String): (WebSocket) -> Unit =
        { ws ->
            server.set(ws)
            ws.send(Frames.welcome(1))
            ws.send(channelFrame(current))
        }

    @Test
    fun `a level 3 hello gets the server's reply channel as live state and the confirming one applies a set`() =
        running {
            rig.script(welcomedWith("glasses"))
            rig.link.start()
            assertTrue(until { rig.link.replyChannel.state.value.live }, "reply.channel taken")
            assertTrue("\"protocol\":4" in rig.hellos.first(), rig.hellos.toString())
            assertEquals(ReplyChannels("glasses", OFFERED, live = true), rig.link.replyChannel.state.value)
            rig.link.replyChannel.set("telegram") { answers += it }
            assertEquals("glasses", rig.link.replyChannel.state.value.current, "nothing changes before the server")
            server.get().send(channelFrame("telegram"))
            assertEquals(ReplyChannelAnswer.Applied, answers.poll(WAIT_S, TimeUnit.SECONDS))
            assertEquals(ReplyChannels("telegram", OFFERED, live = true), rig.link.replyChannel.state.value)
        }

    @Test
    fun `a server that never sends reply channel leaves the state unavailable and no set leaves`() =
        running {
            rig.script { it.send(Frames.welcome(1)) }
            rig.link.start()
            assertTrue(until { rig.link.state.value.connected }, "welcomed")
            rig.link.replyChannel.set("glasses") { answers += it }
            assertEquals(ReplyChannelAnswer.Refused("offline"), answers.poll(FAST_MS, TimeUnit.MILLISECONDS))
            assertEquals(ReplyChannels(), rig.link.replyChannel.state.value)
        }

    @Test
    fun `a lost link keeps the last value not live and the next connection shows the server's value`() =
        running {
            rig.script { ws ->
                welcomedWith("telegram")(ws)
                ws.close(CLOSE_ERROR, null)
            }
            rig.link.start()
            assertTrue(until { rig.link.replyChannel.state.value.current != null }, "reply.channel taken")
            assertTrue(until { !rig.link.replyChannel.state.value.live }, "the link is down")
            assertEquals(ReplyChannels("telegram", OFFERED, live = false), rig.link.replyChannel.state.value)
            rig.script(welcomedWith("telegram"))
            rig.waits.runNext()
            assertTrue(until { rig.link.replyChannel.state.value.live }, "the next connection's reply.channel")
            assertEquals(ReplyChannels("telegram", OFFERED, live = true), rig.link.replyChannel.state.value)
        }

    private companion object {
        const val CLOSE_ERROR = 1011
        const val FAST_MS = 500L
        const val WAIT_S = 5L
        const val WAIT_NS = 5_000_000_000L
        const val POLL_MS = 20L
        const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ4","ts":"2026-11-21T22:00:00Z","""
        val OFFERED = listOf(ReplyChannelChannelsItem("telegram", "Telegram"))

        fun channelFrame(current: String): String =
            HEAD + """"type":"reply.channel","body":{"current":"$current",""" +
                """"channels":[{"platform":"telegram","label":"Telegram"}]}}"""
    }
}
