// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.FakeLc3Decoder
import app.hudcompanion.glasses.gate.NativeAiDecoder
import app.hudcompanion.glasses.gate.NativeAiFrames
import app.hudcompanion.hermeslink.link.VOICE_GRANT_TIMEOUT
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.460: the first "Hey Even" window of APK 5158 on virtual time, through the real decoder and [RenewingSpeech]:
 * WAKE_UP (18 bytes, no field 2: magic 0) gives ENTER `08 01 10 mm 1A 02 08 02` at once, with a fresh magic per frame
 * (T1.461, never the WAKE_UP's). A key that never comes ends the wait after the lane's 10 s (the default of
 * `voice.key_wait_ms`), not 1.5 s: one PROMPT 7, the heartbeat at once and every 2 s until the glasses' EXIT at
 * 19 562 ms, then no frame. A key that comes at 2.5 s gives no
 * PROMPT: the stream opens and gets the audio held while the key was asked first, in order, then the live audio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NativeAiRealFrame5158Test {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** WAKE1 of the diagnosis: `08 01 | 1A 08 08 01 1A 04 ?? ?? ?? ?? | 70 <5-byte varint>`, placeholders filled. */
    private val wake =
        bytes(0x08, 0x01, 0x1A, 0x08, 0x08, 0x01, 0x1A, 0x04, 0x08, 0x05, 0x10, 0x07) +
            bytes(0x70, 0x80, 0x80, 0x80, 0x80, 0x01)

    /** EXIT1: `08 01 | 10 01 | 1A 02 08 03 | 70 <5-byte varint>`. */
    private val exit = bytes(0x08, 0x01, 0x10, 0x01, 0x1A, 0x02, 0x08, 0x03, 0x70, 0x80, 0x80, 0x80, 0x80, 0x01)

    private val sent = mutableListOf<SentFrame>()
    private val traces = mutableListOf<String>()

    private fun TestScope.session(
        keys: SpeechKeys,
        world: FakeSpeechWorld = FakeSpeechWorld({ currentTime }),
    ): NativeAiSession {
        val env = NativeAiEnv({ currentTime }, { traces += it })
        val speech = RenewingSpeech(SpeechPorts(keys, world.opener, { FakeLc3Decoder() }, env))
        val glasses =
            NativeAiGlasses { frame ->
                sent += SentFrame(currentTime, hex(frame))
                true
            }
        val ports = NativeAiPorts(glasses, { FakeSpeechWorld.packets(Int.MAX_VALUE, PACKET_GAP_MS) }, speech, { "ok" })
        return NativeAiSession(ports, env, backgroundScope)
    }

    @Test
    fun `a key that never comes is refused after 10 s with one PROMPT 7, the heartbeat runs until EXIT`() =
        runTest {
            val never =
                SpeechKeys {
                    delay(VOICE_GRANT_TIMEOUT.toMillis()) // the lane's wait, then its Timeout: no key
                    null
                }
            val session = session(never)
            assertEquals(18, wake.size)
            NativeAiDecoder {}.decode(wake)?.let(session::onEvent)
            runCurrent()
            val enter = sent.first()
            assertEquals(shape(0, NativeAiFrames.enter(0)), enter.at to bare(enter.hex), "ENTER at once")
            assertEquals(1, magicOf(enter.hex), "ENTER takes a fresh magic (T1.461), not the WAKE_UP's 0")
            advanceTimeBy(EXIT_AT_MS - currentTime)
            runCurrent()
            val prompts = sent.filter { bare(it.hex) == bare(PROMPT_7) }.map { it.at }
            assertEquals(listOf(KEY_WAIT_MS), prompts, "one PROMPT")
            val beats = sent.filter { it.hex.startsWith(HEARTBEAT_HEAD) }.map { it.at to bare(it.hex) }
            val every2s = (0L until EXIT_AT_MS step BEAT_MS).toList()
            assertEquals(every2s.mapIndexed { n, at -> shape(at, NativeAiFrames.heartbeat(0, n + 1)) }, beats)
            val magics = sent.map { magicOf(it.hex) }
            assertEquals(magics.sorted().distinct(), magics, "every frame a fresh, rising magic: $magics")
            assertTrue("speech: key refused" in traces, "$traces")
            NativeAiDecoder {}.decode(exit)?.let(session::onEvent)
            runCurrent()
            val count = sent.size
            advanceTimeBy(AFTER_MS)
            runCurrent()
            assertEquals(count, sent.size, "no frame after the glasses' EXIT")
            assertFalse(session.busy)
        }

    @Test
    fun `a key that comes at 2_5 s opens the stream with no PROMPT and the held audio goes first, in order`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }, grantMs = LATE_KEY_MS)
            val session = session(world.keys, world)
            NativeAiDecoder {}.decode(wake)?.let(session::onEvent)
            runCurrent()
            advanceTimeBy(LIVE_UNTIL_MS)
            runCurrent()
            assertEquals(emptyList<SentFrame>(), sent.filter { bare(it.hex) == bare(PROMPT_7) }, "no PROMPT")
            assertFalse("speech: key refused" in traces, "$traces")
            assertEquals(listOf(false), world.renewals, "one key, asked once")
            val stream = world.streams.single()
            assertEquals(LATE_KEY_MS, stream.openedAt, "the stream opened when the key came")
            val samples = stream.pcm.map { it[0].toInt() and BYTE }
            val packets = (LIVE_UNTIL_MS / PACKET_GAP_MS).toInt()
            assertEquals((0 until packets).flatMap { n -> List(FRAMES) { n } }, samples, "every frame, held ones first")
            val opened = traces.single { it.startsWith("speech: stream open n=1 ") }
            val flushed = opened.substringAfter("flushed=").toInt()
            assertTrue(flushed >= (LATE_KEY_MS / PACKET_GAP_MS - 1) * FRAMES, opened)
            session.stop()
        }

    private companion object {
        private const val PROMPT_7 = "080710004a020807"
        private const val HEARTBEAT_HEAD = "0809"
        private const val BEAT_MS = 2_000L
        private const val KEY_WAIT_MS = 10_000L
        private const val EXIT_AT_MS = 19_562L
        private const val AFTER_MS = 10_000L
        private const val LATE_KEY_MS = 2_500L
        private const val LIVE_UNTIL_MS = 5_000L
        private const val PACKET_GAP_MS = 50L // 20 packets/s, as the left arm sent them
        private const val FRAMES = 5
        private const val BYTE = 0xFF
    }
}
