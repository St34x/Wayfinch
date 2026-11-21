// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.MsgInStt
import app.hudcompanion.protocol.generated.VoiceSessionBody
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import app.hudcompanion.protocol.generated.VoiceTokenRefusedReason
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** What the lane sent, through a fake session: `sendVoice` takes it while [accepts] (else: no welcomed connection). */
class FakeVoiceWire {
    var accepts = true
    var throws = false
    val sent = CopyOnWriteArrayList<Pair<VoiceSessionBody, String>>()
    val spoken = CopyOnWriteArrayList<MsgInBody>()
    val lines = CopyOnWriteArrayList<String>()
    private var next = 0

    private fun ids(): String = VoiceFixture.id(++next)

    private fun send(
        body: VoiceSessionBody,
        id: String,
    ): Boolean {
        check(!throws) { "socket gone" }
        if (accepts) sent += body to id
        return accepts
    }

    private fun sendIn(body: MsgInBody): String? = if (accepts) ids().also { spoken += body } else null

    fun lane(): VoiceLane = VoiceLane(VoicePorts(::ids, ::send, ::sendIn), SessionLog { lines += it })
}

/**
 * T1.445 Given/When/Then on the lane alone, virtual time (the 10 s is the test scheduler's clock): one
 * `voice.session` with a new ULID, only the `voice.token` with the same `sessionId` AND `corr` answers it, `Timeout`
 * at 10 s (T1.460: the default of `voice.key_wait_ms`; a grant at 2.5 s is taken) and a later grant dropped,
 * `Offline` at once without a welcomed connection, `Refused(reason)`, `Revoked`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceLaneTest {
    private val wire = FakeVoiceWire()
    private val lane = wire.lane()

    private fun TestScope.ask(followUp: Boolean = false) =
        async { lane.requestGrant(VoiceSessionOrigin.WAKE, followUp) }

    @Test
    fun `requestGrant sends one voice_session with a new ULID and returns the matching grant`() =
        runTest {
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            assertEquals(VoiceSessionOrigin.WAKE, body.origin)
            assertNull(body.followUp, "followUp is sent only when true")
            assertTrue(ULID.matches(body.sessionId) && ULID.matches(corr), "$body / $corr")
            assertNotEquals(body.sessionId, corr, "the sessionId is not the envelope id")
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            val grant = (call.await() as VoiceGrantResult.Granted).grant
            assertEquals(body.sessionId, grant.sessionId)
            assertEquals(VoiceFixture.ENDPOINT, grant.endpoint)
            assertEquals(35L, grant.sessionCapS)
            assertEquals(VoiceFixture.TOKEN, grant.takeToken())
            assertNull(grant.takeToken(), "the token is handed out once")
            assertEquals(listOf("link: voice granted"), wire.lines)
        }

    @Test
    fun `each request has its own sessionId and corr`() =
        runTest {
            repeat(2) {
                val call = ask()
                runCurrent()
                val (body, corr) = wire.sent.last()
                lane.answer(VoiceFixture.grant(body.sessionId, corr))
                assertTrue(call.await() is VoiceGrantResult.Granted)
            }
            val keys = wire.sent.flatMap { (body, corr) -> listOf(body.sessionId, corr) }
            assertEquals(4, keys.toSet().size, keys.toString())
        }

    @Test
    fun `a voice_token with another sessionId, another corr or no corr is ignored`() =
        runTest {
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            lane.answer(VoiceFixture.grant(VoiceFixture.id(OTHER), corr))
            lane.answer(VoiceFixture.grant(body.sessionId, VoiceFixture.id(OTHER)))
            lane.answer(VoiceFixture.grant(body.sessionId, null))
            lane.answer(
                VoiceFixture.envelope(VoiceFixture.refusedText(body.sessionId, VoiceFixture.id(OTHER), "cap_reached")),
            )
            runCurrent()
            assertFalse(call.isCompleted, "no mismatched token answers the request")
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            assertTrue(call.await() is VoiceGrantResult.Granted)
            assertEquals(List(4) { "link: voice dropped" } + "link: voice granted", wire.lines)
        }

    @Test
    fun `no answer within 10 s is Timeout and a late grant is dropped`() =
        runTest {
            val call = ask()
            advanceTimeBy(TIMEOUT_MS - 1)
            runCurrent()
            assertFalse(call.isCompleted, "still waiting at 9999 ms")
            advanceTimeBy(1)
            runCurrent()
            assertEquals(VoiceGrantResult.Timeout, call.await())
            assertEquals(TIMEOUT_MS, currentTime)
            val (body, corr) = wire.sent.single()
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            assertEquals(listOf("link: voice timeout", "link: voice dropped"), wire.lines)
            val next = ask()
            runCurrent()
            lane.answer(VoiceFixture.grant(body.sessionId, corr)) // the old request's answer again: not this one's
            runCurrent()
            assertFalse(next.isCompleted)
            next.cancel()
        }

    @Test
    fun `a key that never comes is refused as Timeout after exactly 10 s`() =
        runTest {
            val result = lane.requestGrant(VoiceSessionOrigin.WAKE)
            assertEquals(VoiceGrantResult.Timeout, result)
            assertEquals(TIMEOUT_MS, currentTime, "refused at 10 000 ms, not before")
            assertEquals(1, wire.sent.size, "one voice.session, never re-sent")
            assertEquals(listOf("link: voice timeout"), wire.lines)
        }

    @Test
    fun `a key that arrives at 2_5 s is Granted`() =
        runTest {
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            advanceTimeBy(LATE_MS)
            runCurrent()
            assertFalse(call.isCompleted, "still waiting at 2500 ms")
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            val grant = (call.await() as VoiceGrantResult.Granted).grant
            assertEquals(LATE_MS, currentTime)
            assertEquals(VoiceFixture.TOKEN, grant.takeToken())
            assertEquals(listOf("link: voice granted"), wire.lines)
        }

    @Test
    fun `the wait of one request is the caller's, the setting value`() =
        runTest {
            val short = async { lane.requestGrant(VoiceSessionOrigin.WAKE, wait = Duration.ofMillis(SHORT_MS)) }
            advanceTimeBy(SHORT_MS - 1)
            runCurrent()
            assertFalse(short.isCompleted)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(VoiceGrantResult.Timeout, short.await())
            assertEquals(SHORT_MS, currentTime)
        }

    @Test
    fun `the grant timeout is 10 s, the default of the setting voice_key_wait_ms`() {
        assertEquals(Duration.ofMillis(TIMEOUT_MS), VOICE_GRANT_TIMEOUT)
        assertEquals(TIMEOUT_MS, SettingKeys.VOICE_KEY_WAIT_MS.default.toLong())
        assertEquals("voice.key_wait_ms", SettingKeys.VOICE_KEY_WAIT_MS.name)
    }

    @Test
    fun `every lane line also reaches the mirror sink, and a throwing sink loses only its copy`() =
        runTest {
            val mirrored = mutableListOf<String>()
            lane.mirror { mirrored += it }
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            lane.answer(VoiceFixture.grant(VoiceFixture.id(OTHER), corr))
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            call.await()
            lane.mirror { error("sink gone") }
            assertEquals(VoiceGrantResult.Timeout, lane.requestGrant(VoiceSessionOrigin.WAKE))
            lane.mirror(null)
            val expected = listOf("link: voice dropped", "link: voice granted")
            assertEquals(expected, mirrored)
            assertEquals(expected + "link: voice timeout", wire.lines, "the link's own log keeps every line")
        }

    @Test
    fun `no welcomed connection is Offline at once and a throwing send too`() =
        runTest {
            wire.accepts = false
            assertEquals(VoiceGrantResult.Offline, lane.requestGrant(VoiceSessionOrigin.WAKE))
            wire.accepts = true
            wire.throws = true
            assertEquals(VoiceGrantResult.Offline, lane.requestGrant(VoiceSessionOrigin.PTT))
            assertEquals(0L, currentTime, "no wait")
            assertTrue(wire.sent.isEmpty())
        }

    @Test
    fun `refused cap_reached is Refused CAP_REACHED`() =
        runTest {
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            lane.answer(VoiceFixture.envelope(VoiceFixture.refusedText(body.sessionId, corr, "cap_reached")))
            assertEquals(VoiceGrantResult.Refused(VoiceTokenRefusedReason.CAP_REACHED), call.await())
            assertEquals(listOf("link: voice refused cap_reached"), wire.lines)
        }

    @Test
    fun `the end of the connection is Offline, a revocation Revoked and later requests are not sent`() =
        runTest {
            val lost = ask()
            runCurrent()
            lane.ended(revoked = false)
            assertEquals(VoiceGrantResult.Offline, lost.await())
            val revoked = ask()
            runCurrent()
            lane.ended(revoked = true)
            assertEquals(VoiceGrantResult.Revoked, revoked.await())
            assertEquals(2, wire.sent.size)
            assertEquals(VoiceGrantResult.Revoked, lane.requestGrant(VoiceSessionOrigin.WAKE))
            lane.ended(revoked = false)
            assertEquals(VoiceGrantResult.Revoked, lane.requestGrant(VoiceSessionOrigin.WAKE), "revoked for good")
            assertEquals(2, wire.sent.size, "nothing sent after the revocation")
            assertEquals(0L, currentTime)
        }

    @Test
    fun `a revocation wipes a grant not yet used, and a newer grant wipes the one before it`() =
        runTest {
            val first = granted()
            val second = granted()
            assertNull(first.takeToken(), "spent by the newer grant")
            lane.ended(revoked = true)
            assertNull(second.takeToken(), "wiped by the revocation")
        }

    @Test
    fun `followUp true is sent`() =
        runTest {
            val call = ask(followUp = true)
            runCurrent()
            val (body, _) = wire.sent.single()
            assertEquals(true, body.followUp)
            call.cancel()
        }

    @Test
    fun `a second request waits for the first`() =
        runTest {
            val first = ask()
            val second = ask()
            runCurrent()
            assertEquals(1, wire.sent.size, "one voice.session in flight")
            val (body, corr) = wire.sent.single()
            lane.answer(VoiceFixture.grant(body.sessionId, corr))
            assertTrue(first.await() is VoiceGrantResult.Granted)
            runCurrent()
            assertEquals(2, wire.sent.size)
            second.cancel()
        }

    @Test
    fun `the token is in no log line, toString or rendering of the result`() =
        runTest {
            val call = ask()
            runCurrent()
            val (body, corr) = wire.sent.single()
            val frame = VoiceFixture.grant(body.sessionId, corr)
            lane.answer(frame)
            val result = call.await()
            val shown = wire.lines + listOf("$result", "${(result as VoiceGrantResult.Granted).grant}", "$frame")
            assertEquals(emptyList<String>(), leaks(shown))
            assertEquals(1, leaks(shown + "link: voice granted ${VoiceFixture.TOKEN}").size, "planted: a logged token")
        }

    @Test
    fun `sendSpoken is msg_in with the voice origin and stt, null without a connection and once revoked`() {
        val stt = MsgInStt(VoiceFixture.id(1), "soniox", AUDIO_MS)
        assertNotNull(lane.sendSpoken("a", VoiceSessionOrigin.WAKE, stt))
        assertNotNull(lane.sendSpoken("b", VoiceSessionOrigin.PTT, stt))
        assertEquals(listOf(MsgInOrigin.WAKE, MsgInOrigin.PTT), wire.spoken.map { it.origin })
        assertEquals(listOf(stt, stt), wire.spoken.map { it.stt })
        wire.accepts = false
        assertNull(lane.sendSpoken("c", VoiceSessionOrigin.WAKE, stt), "link down: null, nothing queued")
        wire.accepts = true
        lane.ended(revoked = true)
        assertNull(lane.sendSpoken("d", VoiceSessionOrigin.WAKE, stt), "revoked")
        assertEquals(2, wire.spoken.size)
    }

    private fun TestScope.granted(): VoiceGrant {
        val call = ask()
        runCurrent()
        val (body, corr) = wire.sent.last()
        lane.answer(VoiceFixture.grant(body.sessionId, corr))
        runCurrent()
        return (call.getCompleted() as VoiceGrantResult.Granted).grant
    }

    private companion object {
        private const val TIMEOUT_MS = 10_000L
        private const val LATE_MS = 2_500L
        private const val SHORT_MS = 1_500L
        const val AUDIO_MS = 900L
        const val OTHER = 900
        val ULID = Regex("^[0-7][0-9A-HJKMNP-TV-Z]{25}$")

        fun leaks(texts: List<String>): List<String> = texts.filter { VoiceFixture.TOKEN in it }
    }
}
