// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.StateFixture
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.decodeEnvelope
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.24b with OkHttp's callbacks driven by hand: one live socket, one terminal event per connection (the first wins),
 * an attempt only when `mayConnect()` or a granted tap allows it, `msg.in` only while welcomed (T1.24e carries).
 */
class LinkSessionGateTest {
    private val fx = StateFixture()
    private val opened = mutableListOf<Pair<LinkConnection, FakeSocket>>()
    private val io =
        SessionIo(open = { _, listener ->
            FakeSocket().also { opened += (listener as LinkConnection) to it }
        })
    private val session = LinkSession(fx.states, SessionSetup(Frames.hello, SeqFloor(0)), {}, io)
    private val request = Request.Builder().url("https://example.com/ws").build()
    private val plan = LinkPlan.Connect(OkHttpClient(), request)
    private val socketOf get() = opened.last().second
    private val connection get() = opened.last().first

    private fun upgraded() =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(101)
            .message("")
            .build()

    @Test
    fun `at most one live socket - a second attempt opens nothing until the first ended`() {
        assertTrue(session.open(plan))
        assertFalse(session.open(plan))
        assertEquals(1, opened.size)
        connection.onFailure(socketOf, java.io.IOException("lost"), null)
        assertTrue(session.open(plan))
        assertEquals(2, opened.size)
    }

    @Test
    fun `in re-enrol only a granted tap opens a socket, so onConnected ends re-enrol only after it`() {
        assertTrue(session.open(plan))
        connection.onClosing(socketOf, UNAUTHORIZED, "")
        assertEquals(LinkState.REENROL, fx.states.state)
        assertFalse(session.open(plan))
        assertEquals(1, opened.size)
        assertTrue(session.openAfterTap(plan))
        assertEquals(2, opened.size)
    }

    @Test
    fun `one terminal event per connection - a late close of the old socket does not spend the tap`() {
        assertTrue(session.open(plan))
        val (old, oldSocket) = opened.last()
        old.onClosing(oldSocket, UNAUTHORIZED, "")
        assertTrue(session.openAfterTap(plan))
        old.onClosed(oldSocket, UNAUTHORIZED, "")
        old.onFailure(oldSocket, java.io.IOException("late"), null)
        assertEquals(LinkState.REENROL, fx.states.state)
        assertFalse(fx.states.mayConnect())
        assertFalse(fx.states.tryAgain(), "the tap's attempt is still running")
        connection.onClosing(socketOf, UNAUTHORIZED, "")
        assertTrue(fx.states.tryAgain(), "one tap needed, not two")
    }

    @Test
    fun `onOpen sends the hello only, msg_in goes out only while welcomed`() {
        val body = MsgInBody("hi", MsgInOrigin.TYPED)
        assertTrue(session.open(plan))
        connection.onOpen(socketOf, upgraded())
        assertEquals(listOf("hello"), socketOf.types())
        assertNull(session.send(body))
        connection.onMessage(socketOf, Frames.welcome(1))
        assertNotNull(session.send(body))
        assertEquals(listOf("hello", "msg.in"), socketOf.types())
        connection.onClosing(socketOf, NORMAL, "")
        assertNull(session.send(body))
    }

    @Test
    fun `a 10 000-byte msg_in leaves whole as parts that name the first id, joined they are the text`() {
        val text = "\u20ac".repeat(3333) + "a" // 10 000 bytes, over the old 2000-byte cut
        assertTrue(session.open(plan))
        connection.onOpen(socketOf, upgraded())
        connection.onMessage(socketOf, Frames.welcome(1))
        val id = session.send(MsgInBody(text, MsgInOrigin.TYPED))
        val frames = socketOf.sent.drop(1).map { decodeEnvelope(it) }
        assertEquals(5, frames.size)
        assertEquals(id, frames.first().id, "send returns the id of part 0")
        val bodies = frames.map { it.body as MsgInBody }
        assertEquals(text, bodies.joinToString("") { it.text })
        assertEquals((0L..4L).toList(), bodies.map { it.part })
        assertEquals(listOf(null) + List(4) { id }, bodies.map { it.partOf })
        assertEquals(List(4) { false } + listOf(null), bodies.map { it.final })
        assertEquals(5, frames.map { it.id }.toSet().size, "every part has its own envelope id")
    }

    @Test
    fun `a 200 000-byte msg_in leaves whole`() {
        val text = "abcdefghij".repeat(20_000)
        assertTrue(session.open(plan))
        connection.onOpen(socketOf, upgraded())
        connection.onMessage(socketOf, Frames.welcome(1))
        assertNotNull(session.send(MsgInBody(text, MsgInOrigin.TYPED)))
        val bodies = socketOf.sent.drop(1).map { decodeEnvelope(it).body as MsgInBody }
        assertEquals(text, bodies.joinToString("") { it.text })
    }

    @Test
    fun `a binary frame ends the connection with one Lost`() {
        assertTrue(session.open(plan))
        connection.onMessage(socketOf, ByteString.EMPTY)
        assertTrue(socketOf.cancelled)
        assertEquals(LinkState.NO_CONNECTION, fx.states.state)
        assertTrue(session.open(plan))
    }

    /** A WebSocket that records what the phone sends. */
    class FakeSocket : WebSocket {
        val sent = mutableListOf<String>()
        var cancelled = false

        fun types(): List<String> =
            sent.map {
                TYPE
                    .find(it)
                    ?.groupValues
                    ?.get(1)
                    .orEmpty()
            }

        override fun request(): Request = Request.Builder().url("https://example.com/ws").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean = sent.add(text)

        override fun send(bytes: ByteString): Boolean = false

        override fun close(
            code: Int,
            reason: String?,
        ): Boolean = true

        override fun cancel() {
            cancelled = true
        }

        private companion object {
            val TYPE = Regex(""""type":"([a-z.]+)"""")
        }
    }

    private companion object {
        const val UNAUTHORIZED = 4401
        const val NORMAL = 1000
    }
}
