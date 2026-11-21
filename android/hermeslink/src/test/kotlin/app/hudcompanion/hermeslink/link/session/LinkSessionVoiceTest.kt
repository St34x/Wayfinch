// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.VoiceFixture
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.VoiceSessionBody
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import app.hudcompanion.protocol.generated.VoiceTokenBody
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.445 at the session: a numberless `voice.token` of the welcomed connection goes to the owner's `voiceToken` only
 * (never the inbox, never acked, never logged); before the `welcome` it is refused; one with a `seq` is refused by
 * the codec. `sendVoice` puts the given envelope id on the wire only on a welcomed, live connection.
 */
class LinkSessionVoiceTest {
    private val rig = SessionRig(ackDelayMillis = 10)
    private val sessionId = VoiceFixture.id(1)
    private val corr = VoiceFixture.id(2)

    private fun welcomed() {
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1))
    }

    private fun inboxEmpty(): Boolean =
        runBlocking { withTimeoutOrNull(QUIET_MS) { rig.session.incoming.first() } } == null

    @Test
    fun `a voice_token after the welcome reaches voiceToken only, unacked and unlogged`() {
        welcomed()
        rig.text(VoiceFixture.grantText(sessionId, corr))
        val frame = rig.voiceTokens.single()
        assertEquals(corr, frame.corr)
        assertEquals(sessionId, (frame.body as VoiceTokenBody).sessionId)
        assertTrue(inboxEmpty(), "a voice.token never enters the inbox")
        assertEquals(emptyList<Long>(), rig.acks())
        assertTrue(rig.log.none { VoiceFixture.TOKEN in it }, rig.log.toString())
        assertTrue(rig.decisions.isEmpty(), "the connection stays up")
    }

    @Test
    fun `a voice_token before the welcome is refused unprocessed`() {
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(VoiceFixture.grantText(sessionId, corr))
        assertTrue(rig.voiceTokens.isEmpty())
        assertEquals(listOf(1002), rig.socket.closes)
    }

    @Test
    fun `a voice_token with a seq is refused by the codec and ends the connection`() {
        welcomed()
        rig.text(VoiceFixture.grantText(sessionId, corr).replace("\"type\":", "\"seq\":5,\"type\":"))
        assertTrue(rig.voiceTokens.isEmpty())
        assertTrue(rig.socket.cancelled, "ended frame_refused")
        assertTrue(rig.log.none { VoiceFixture.TOKEN in it }, rig.log.toString())
    }

    @Test
    fun `sendVoice goes out with the given id on a welcomed connection only`() {
        val body = VoiceSessionBody(sessionId, VoiceSessionOrigin.WAKE)
        assertFalse(rig.session.sendVoice(body, corr), "no connection")
        assertTrue(rig.open())
        rig.upgrade()
        assertFalse(rig.session.sendVoice(body, corr), "not welcomed")
        assertEquals(listOf("hello"), rig.socket.types())
        rig.text(Frames.welcome(1))
        assertTrue(rig.session.sendVoice(body, corr))
        val sent = rig.socket.sent.last()
        assertEquals(corr, checkNotNull(VoiceFixture.ID.find(sent)).groupValues[1])
        assertEquals(sessionId, checkNotNull(VoiceFixture.SESSION_ID.find(sent)).groupValues[1])
        assertTrue("\"origin\":\"wake\"" in sent && "followUp" !in sent, sent)
        rig.closed(1000)
        assertFalse(rig.session.sendVoice(body, corr), "ended")
        assertNull(rig.session.send(MsgInBody("x", MsgInOrigin.TYPED)))
    }

    private companion object {
        const val QUIET_MS = 300L
    }
}
