// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ErrorBody
import app.hudcompanion.protocol.generated.ReplyChannelBody
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import app.hudcompanion.protocol.generated.ReplyChannelSetBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The reply-channel lane without a socket: the state is the last `reply.channel` that passes the state rule, kept in
 * memory while the link is down and marked not live; a set leaves only for `glasses` or a platform of the last
 * `channels`; THE `reply_channel_unavailable` naming the set's id refuses it; a revocation empties the state.
 */
class ReplyChannelLaneTest {
    private val sent = mutableListOf<Pair<ReplyChannelSetBody, String>>()
    private val answers = mutableListOf<ReplyChannelAnswer>()
    private var accept = true

    private fun lane(): ReplyChannelLane =
        ReplyChannelLane({ SET_ID }) { body, id -> accept.also { if (it) sent += body to id } }

    private fun ReplyChannelLane.feed(body: Body) = answer(Envelope(1, OTHER_ID, TS, body = body))

    private fun ReplyChannelLane.live(current: String = APP) = feed(ReplyChannelBody(current, OFFERED))

    @Test
    fun `a new lane holds no value and is not live`() {
        assertEquals(ReplyChannels(), lane().state.value)
        assertEquals(ReplyChannels(null, emptyList(), false), lane().state.value)
    }

    @Test
    fun `a reply channel frame becomes the live state in the server's order`() {
        val lane = lane()
        lane.live("telegram")
        assertEquals(ReplyChannels("telegram", OFFERED, live = true), lane.state.value)
    }

    @Test
    fun `after the connection ends the last values stay and the state is not live`() {
        val lane = lane()
        lane.live("telegram")
        lane.ended()
        assertEquals(ReplyChannels("telegram", OFFERED, live = false), lane.state.value)
    }

    @Test
    fun `a set while no reply channel is live sends nothing and answers offline`() {
        val lane = lane()
        lane.set(APP) { answers += it }
        lane.live()
        lane.ended()
        lane.set("telegram") { answers += it }
        assertEquals(emptyList<Pair<ReplyChannelSetBody, String>>(), sent)
        assertEquals(listOf(ReplyChannelAnswer.Refused("offline"), ReplyChannelAnswer.Refused("offline")), answers)
    }

    @Test
    fun `a set for a platform not in the last channels sends nothing and answers not_offered`() {
        val lane = lane()
        lane.live()
        listOf("slack", "Telegram", "api_server", "webhook", "").forEach { lane.set(it) { a -> answers += a } }
        assertEquals(emptyList<Pair<ReplyChannelSetBody, String>>(), sent)
        assertEquals(List(5) { ReplyChannelAnswer.Refused("not_offered") }, answers)
        assertEquals(ReplyChannels(APP, OFFERED, live = true), lane.state.value)
    }

    @Test
    fun `a set for the app or an offered platform sends only that platform with a new id`() {
        val lane = lane()
        lane.live()
        lane.set("telegram")
        lane.set(APP)
        assertEquals(listOf(ReplyChannelSetBody("telegram") to SET_ID, ReplyChannelSetBody(APP) to SET_ID), sent)
    }

    @Test
    fun `the state changes only on the confirming reply channel and the set answers Applied`() {
        val lane = lane()
        lane.live()
        lane.set("telegram") { answers += it }
        assertEquals(APP, lane.state.value.current, "nothing changes before the server confirms")
        assertEquals(emptyList<ReplyChannelAnswer>(), answers)
        lane.live("telegram")
        assertEquals("telegram", lane.state.value.current)
        assertEquals(listOf<ReplyChannelAnswer>(ReplyChannelAnswer.Applied), answers)
    }

    @Test
    fun `reply_channel_unavailable naming the set's id refuses it and the state keeps its value`() {
        val lane = lane()
        lane.live()
        lane.set("telegram") { answers += it }
        lane.answer(Envelope(1, OTHER_ID, TS, corr = SET_ID, body = ErrorBody(UNAVAILABLE, "no")))
        lane.live()
        assertEquals(listOf(ReplyChannelAnswer.Refused(UNAVAILABLE)), answers)
        assertEquals(ReplyChannels(APP, OFFERED, live = true), lane.state.value)
    }

    @Test
    fun `a refusal naming another id or none is dropped and the set still waits`() {
        val lane = lane()
        lane.live()
        lane.set("telegram") { answers += it }
        lane.answer(Envelope(1, OTHER_ID, TS, corr = OTHER_ID, body = ErrorBody(UNAVAILABLE, "no")))
        lane.answer(Envelope(1, OTHER_ID, TS, body = ErrorBody(UNAVAILABLE, "no")))
        assertEquals(emptyList<ReplyChannelAnswer>(), answers)
        lane.ended()
        assertEquals(listOf(ReplyChannelAnswer.Refused("offline")), answers, "a connection end answers the waiting set")
    }

    @Test
    fun `a reply channel naming a platform twice or a current outside its channels leaves the state unchanged`() {
        val lane = lane()
        lane.live("telegram")
        val twice = listOf(TELEGRAM, ReplyChannelChannelsItem("telegram", "Telegram two"))
        lane.feed(ReplyChannelBody(APP, twice))
        lane.feed(ReplyChannelBody("slack", OFFERED))
        lane.feed(ReplyChannelBody("telegram", emptyList()))
        assertEquals(ReplyChannels("telegram", OFFERED, live = true), lane.state.value)
    }

    @Test
    fun `a set that does not go out answers offline at once`() {
        val lane = lane()
        lane.live()
        accept = false
        lane.set("telegram") { answers += it }
        assertEquals(listOf(ReplyChannelAnswer.Refused("offline")), answers)
    }

    @Test
    fun `a revocation empties the state and answers a waiting set offline`() {
        val lane = lane()
        lane.live("telegram")
        lane.set(APP) { answers += it }
        lane.revoked()
        assertEquals(ReplyChannels(), lane.state.value)
        assertEquals(listOf(ReplyChannelAnswer.Refused("offline")), answers)
        assertTrue(sent.single().first == ReplyChannelSetBody(APP), sent.toString())
    }

    private companion object {
        const val APP = "glasses"
        const val UNAVAILABLE = "reply_channel_unavailable"
        const val SET_ID = "01HZZZZZZZZZZZZZZZZZZZZ001"
        const val OTHER_ID = "01HZZZZZZZZZZZZZZZZZZZZ002"
        private const val TS = "2026-11-21T22:00:00Z"
        val TELEGRAM = ReplyChannelChannelsItem("telegram", "Telegram")
        val OFFERED = listOf(TELEGRAM, ReplyChannelChannelsItem("matrix", "Matrix"))
    }
}
