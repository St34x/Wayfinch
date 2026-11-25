// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.ReplyChannelAnswer
import app.hudcompanion.hermeslink.link.ReplyChannelLane
import app.hudcompanion.hermeslink.link.ReplyChannels
import app.hudcompanion.hermeslink.link.VoiceFixture
import app.hudcompanion.hermeslink.link.state.StateFixture
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ReplyChannelBody
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Protocol level 3 in the session: a `reply.channel` and an `error` `reply_channel_unavailable` with a `corr` go to the
 * reply-channel lane only (never the inbox); a hostile `reply.channel` is refused by the codec and ends the
 * connection; a frame of a connection that is no longer the live one reaches nobody; the live connection's end is told
 * before its decision.
 */
class SessionCoreReplyChannelTest {
    private fun core() = SessionCore(SeqFloor(0), ::decodeIncoming)

    @Test
    fun `a reply channel after the welcome goes to the reply channel lane and is never delivered`() {
        val core = core()
        core.onText(Frames.welcome(0))
        val step = core.onText(channelFrame("glasses", ITEM))
        assertTrue(step is Step.ReplyChannel, step.toString())
        val body = (step as Step.ReplyChannel).frame.body as ReplyChannelBody
        assertEquals("glasses", body.current)
        assertEquals(listOf("telegram"), body.channels.map { it.platform })
    }

    @Test
    fun `an error reply_channel_unavailable with a corr goes to the lane and one without a corr is skipped`() {
        val core = core()
        core.onText(Frames.welcome(0))
        val refusal = core.onText(refusalFrame(SET_ID))
        assertTrue(refusal is Step.ReplyChannel, refusal.toString())
        assertEquals(SET_ID, (refusal as Step.ReplyChannel).frame.corr)
        assertEquals(Step.Skip, core.onText(Frames.error("reply_channel_unavailable")))
    }

    @Test
    fun `a hostile reply channel is refused by the codec and ends the connection`() {
        val many = (1..17).joinToString(",") { """{"platform":"p$it","label":"P$it"}""" }
        val hostile =
            listOf(
                channelFrame("glasses", many),
                channelFrame("glasses", """{"platform":"telegram","label":"Tele\u202Egram"}"""),
                channelFrame("glasses", """{"platform":"telegram","label":"Telegram","chat":"1"}"""),
                channelFrame("glasses", ITEM).replace("\"body\":{", "\"body\":{\"chatId\":\"1\","),
                channelFrame("glasses", ITEM).replace("\"type\":", "\"seq\":1,\"type\":"),
            )
        hostile.forEach { text ->
            val core = core()
            core.onText(Frames.welcome(0))
            val step = core.onText(text)
            assertTrue(step is Step.End && step.reason == EndReason.FRAME_REFUSED, "$step for $text")
        }
    }

    @Test
    fun `a reply channel before the welcome is refused unprocessed`() {
        assertEquals(Step.Refuse(EndReason.NOT_WELCOMED), core().onText(channelFrame("glasses", ITEM)))
    }

    @Test
    fun `only the live connection's reply channel reaches the owner and its end is told once the live slot is free`() {
        val world = World()
        assertTrue(world.session.open(PLAN))
        val (first, socket) = world.opened.last()
        first.onMessage(socket, Frames.welcome(0))
        first.onMessage(socket, channelFrame("glasses", ITEM))
        assertEquals(1, world.frames.size)
        first.onClosed(socket, NORMAL, "")
        assertEquals(listOf(false), world.liveAtEnd)
        first.onMessage(socket, channelFrame("telegram", ITEM))
        world.session.replyChannel(first, decodedChannel())
        assertEquals(1, world.frames.size, "a closed or not-live connection hands on nothing")
        world.fx.advance(HOUR_S)
        assertTrue(world.session.open(PLAN))
        val (second, again) = world.opened.last()
        second.onMessage(again, Frames.welcome(0))
        world.session.replyChannel(first, decodedChannel())
        assertEquals(1, world.frames.size, "the old connection's frame is dropped after a reconnect")
        second.onMessage(again, channelFrame("telegram", ITEM))
        assertEquals(2, world.frames.size)
    }

    @Test
    fun `a set on the live connection goes out as platform only and its refusal by id keeps the state`() {
        val world = World()
        val answers = mutableListOf<ReplyChannelAnswer>()
        assertTrue(world.session.open(PLAN))
        val (connection, socket) = world.opened.last()
        connection.onMessage(socket, Frames.welcome(0))
        connection.onMessage(socket, channelFrame("glasses", ITEM))
        world.lane.set("telegram") { answers += it }
        val set = socket.sent.single { "\"type\":\"reply.channel.set\"" in it }
        assertTrue("\"body\":{\"platform\":\"telegram\"}" in set, set)
        assertTrue(listOf("\"seq\"", "\"corr\"", "\"lane\"").none { it in set }, set)
        connection.onMessage(socket, refusalFrame(OTHER_ID))
        assertEquals(emptyList<ReplyChannelAnswer>(), answers, "another id is not this set's refusal")
        connection.onMessage(socket, refusalFrame(checkNotNull(VoiceFixture.ID.find(set)).groupValues[1]))
        connection.onMessage(socket, channelFrame("glasses", ITEM))
        assertEquals(listOf(ReplyChannelAnswer.Refused("reply_channel_unavailable")), answers)
        assertEquals(ReplyChannels("glasses", listOf(TELEGRAM), live = true), world.lane.state.value)
    }

    private class World {
        val fx = StateFixture()
        val frames = CopyOnWriteArrayList<Envelope>()
        val liveAtEnd = CopyOnWriteArrayList<Boolean>()
        val opened = CopyOnWriteArrayList<Pair<LinkConnection, SessionRig.RecordingSocket>>()
        private val events =
            object : SessionEvents by NoSessionEvents {
                override fun replyChannel(frame: Envelope) {
                    frames += frame
                    lane.answer(frame)
                }

                override fun liveEnded() {
                    liveAtEnd += session.isLive()
                    lane.ended()
                }
            }
        val session: LinkSession =
            LinkSession(
                fx.states,
                SessionSetup(Frames.hello, SeqFloor(0), events),
                {},
                SessionIo(open = { _, listener ->
                    SessionRig.RecordingSocket().also { opened += (listener as LinkConnection) to it }
                }),
            )
        val lane = ReplyChannelLane(session.frames::newId, session::sendReplyChannel)
    }

    private companion object {
        const val SET_ID = "01HZZZZZZZZZZZZZZZZZZZZ001"
        const val OTHER_ID = "01HZZZZZZZZZZZZZZZZZZZZ002"
        const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ0","ts":"2026-11-21T22:00:00Z","""
        private const val ITEM = """{"platform":"telegram","label":"Telegram"}"""
        private const val NORMAL = 1000
        private const val HOUR_S = 3600L
        val PLAN = LinkPlan.Connect(OkHttpClient(), Request.Builder().url("https://example.com/ws").build())
        val TELEGRAM = ReplyChannelChannelsItem("telegram", "Telegram")

        fun channelFrame(
            current: String,
            items: String,
        ): String = HEAD + """"type":"reply.channel","body":{"current":"$current","channels":[$items]}}"""

        fun refusalFrame(corr: String): String =
            HEAD + """"corr":"$corr","type":"error","body":{"code":"reply_channel_unavailable","message":"no"}}"""

        private fun decodedChannel(): Envelope =
            (decodeIncoming(channelFrame("telegram", ITEM)) as CodecResult.Ok<Envelope>).value
    }
}
