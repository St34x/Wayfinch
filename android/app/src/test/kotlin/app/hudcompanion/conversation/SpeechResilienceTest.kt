// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SPEECH-RESILIENCE G1 and G2: a silent drop of the socket is found by the ping and the stream is renewed through the
 * early-close path; a provider error 408 or 5xx renews the stream, every other error still fails the turn.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeechResilienceTest {
    @Test
    fun `a healthy stream is pinged every 5 s with numbered ids, its answers keep it, and no stream is renewed`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS)
            RenewingSpeech(world.ports()).transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN)).toList()

            val stream = world.streams.single()
            assertTrue(stream.pings.size in 10..12, "pings=${stream.pings}")
            assertEquals((1..stream.pings.size).toList(), stream.pings, "ids count from 1")
            assertEquals(listOf(false), world.renewals, "no key was asked after the first")
        }

    @Test
    fun `a silent drop is found by the unanswered ping and the stream is renewed with no frame lost after it`() =
        runTest {
            val lines = mutableListOf<String>()
            val world = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { dropFirstAt = DROP_FRAMES }
            val events =
                RenewingSpeech(world.ports(trace = { lines += it }))
                    .transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN))
                    .toList()

            val (dead, fresh) = world.streams
            assertEquals(2, world.streams.size)
            assertEquals(listOf(false, true), world.renewals, "one renewal through the early-close path")
            assertTrue(dead.cancelled, "the dead socket was cancelled")
            assertEquals(listOf(1), dead.pings, "the one ping nobody answered")
            assertTrue("speech: pong late streams=1" in lines, lines.toString())
            assertTrue(dead.lastAudioAt - dead.droppedAt <= 2 * PING_MS, "found within two ping intervals")
            assertTrue(fresh.openedAt - dead.droppedAt <= 2 * PING_MS + GRANT_MS + SLACK_MS)
            assertEquals(
                PACKETS_ONE_MIN * FRAMES,
                dead.pcm.size + fresh.pcm.size,
                "the held audio went to the new stream",
            )
            assertTrue(fresh.finished, "the new stream ended the turn")
            val words =
                events
                    .filterIsInstance<SttEvent.Words>()
                    .last()
                    .text
                    .split(" ")
                    .count { it == "w" }
            assertTrue(words > MANY_WORDS, "the turn goes on after the drop: $words words")
        }

    @Test
    fun `a stream that sends words but answers no ping is alive and is not renewed, and ping 0 sends none`() =
        runTest {
            val mute = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { answersPings = false }
            RenewingSpeech(mute.ports()).transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN)).toList()
            assertEquals(listOf(false), mute.renewals, "any frame shows the socket alive")
            val mutePings = mute.streams.single().pings
            assertTrue(mutePings.size >= 10)

            val off = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS)
            RenewingSpeech(off.ports(NativeAiTiming(sttPingMs = 0)))
                .transcribe(FakeSpeechWorld.packets(PACKETS_ONE_MIN))
                .toList()
            val offPings = off.streams.single().pings
            assertTrue(offPings.isEmpty(), "the setting 0 turns the ping off")
        }

    @Test
    fun `a provider error 408 or 5xx renews the stream on a new key and no audio is lost`() =
        runTest {
            listOf(408, 500, 502, 503, 504, 599).forEach { code ->
                val lines = mutableListOf<String>()
                val world = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { errorAt = 100 }
                world.errorCode = code
                val ports = world.ports(trace = { lines += it })
                RenewingSpeech(ports).transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList()

                assertEquals(listOf(false, true), world.renewals, "code=$code: one renewal")
                assertEquals(PACKETS_SHORT * FRAMES, world.streams.sumOf { it.pcm.size }, "code=$code: no frame lost")
                assertTrue(world.streams.first().cancelled, "code=$code")
                assertTrue("speech: provider error recoverable code=$code n=1" in lines, "code=$code $lines")
            }
        }

    @Test
    fun `every other provider error still fails the turn with the speech error and asks no new key`() =
        runTest {
            listOf(400, 401, 402, 403, 429).forEach { code ->
                val lines = mutableListOf<String>()
                val world = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { errorAt = 100 }
                world.errorCode = code
                val ports = world.ports(trace = { lines += it })
                val failure =
                    runCatching {
                        RenewingSpeech(ports).transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList()
                    }.exceptionOrNull()
                assertEquals(NativeAiFailure.SPEECH, (failure as? NativeAiException)?.failure, "code=$code $failure")
                assertEquals(listOf(false), world.renewals, "code=$code: one key")
                assertTrue("speech: provider error failure=speech code=$code" in lines, "code=$code $lines")
            }
        }

    @Test
    fun `errors in a row end the turn after the renew limit, and words between them start the count again`() =
        runTest {
            val stuck = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { errorAt = 10 }
            stuck.errorStreams = MANY_STREAMS
            val stuckPorts = stuck.ports(NativeAiTiming(sttRenewLimit = THREE_STREAMS))
            val failure =
                runCatching {
                    RenewingSpeech(stuckPorts).transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList()
                }.exceptionOrNull()
            assertEquals(NativeAiFailure.SPEECH, (failure as? NativeAiException)?.failure, "failure=$failure")
            assertEquals(4, stuck.renewals.size, "the first key and three renewals (renew limit 3)")

            val speaking = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { errorAt = ERROR_AFTER_WORDS }
            speaking.errorStreams = THREE_STREAMS
            val speakingPorts = speaking.ports(NativeAiTiming(sttRenewLimit = 1))
            val spoken =
                runCatching {
                    RenewingSpeech(speakingPorts).transcribe(FakeSpeechWorld.packets(PACKETS_TWENTY_SEC)).toList()
                }.exceptionOrNull()
            assertEquals(null, spoken, "words reset the count")
            assertEquals(THREE_STREAMS + 1, speaking.streams.size)
            assertFalse(speaking.streams.any { it.pcm.isEmpty() })
        }

    @Test
    fun `the renew limit 0 is the default and renews every recoverable error, key retries 0 do not end it`() =
        runTest {
            val errors = THREE_STREAMS * THREE_STREAMS
            val endless = FakeSpeechWorld({ currentTime }, capMs = BIG_CAP_MS).apply { errorAt = 10 }
            endless.errorStreams = errors
            val endlessPorts = endless.ports(NativeAiTiming(sttRetries = 0))
            val failure =
                runCatching {
                    RenewingSpeech(endlessPorts).transcribe(FakeSpeechWorld.packets(PACKETS_SHORT)).toList()
                }.exceptionOrNull()
            assertEquals(null, failure, "renew limit 0: no recoverable error ends the turn")
            assertEquals(errors + 1, endless.renewals.size, "the first key and one renewal per error")
            assertEquals(errors + 1, endless.streams.size)
        }

    private companion object {
        const val BIG_CAP_MS = 3_600_000L
        const val PING_MS = 5_000L
        const val GRANT_MS = 300L
        const val SLACK_MS = 200L
        const val FRAMES = 5
        const val PACKETS_ONE_MIN = 600
        const val PACKETS_SHORT = 100
        const val PACKETS_TWENTY_SEC = 200
        const val DROP_FRAMES = 100
        const val MANY_WORDS = 40
        const val MANY_STREAMS = 99
        const val THREE_STREAMS = 3
        const val ERROR_AFTER_WORDS = 120
    }
}
