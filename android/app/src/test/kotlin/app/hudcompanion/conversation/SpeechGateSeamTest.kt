// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.FakeLc3Decoder
import app.hudcompanion.audio.Lc3Decoder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The one noise-gate seam of the speech port (operator 2026-11-18): every decoded PCM frame passes the window's
 * [SpeechGate] before the provider; what it holds back never reaches the provider, what it lets out (a pre-roll
 * included) arrives in order; while it holds audio back the open stream gets a Soniox keepalive at least every
 * `voice.stt_keepalive_ms` (Soniox ends a stream after 20 s with no audio: 408). `speech: end` counts the bytes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeechGateSeamTest {
    private fun ports(
        world: FakeSpeechWorld,
        lines: MutableList<String>,
        gate: SpeechGate?,
        clock: () -> Long,
    ) = SpeechPorts(world.keys, world.opener, { FakeLc3Decoder() }, NativeAiEnv(clock, { lines += it })).also { p ->
        gate?.let { g -> p.gate = { g } }
    }

    private fun MutableList<String>.endLine(): String = single { it.startsWith("speech: end ") }

    @Test
    fun `the default gate passes every frame and the window's end line counts the bytes sent`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            val lines = mutableListOf<String>()
            RenewingSpeech(ports(world, lines, null) { currentTime })
                .transcribe(FakeSpeechWorld.packets(PACKETS))
                .toList()
            val frames = PACKETS * FRAMES_PER_PACKET
            assertEquals(frames, world.streams.sumOf { it.pcm.size })
            val bytes = frames * Lc3Decoder.PCM_BYTES_PER_FRAME
            assertTrue(lines.endLine().contains(" bytes=$bytes keepalives=0 "), lines.endLine())
        }

    @Test
    fun `a gate that holds steady noise sends 0 bytes and keeps the stream alive with a keepalive under 20 s`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            val lines = mutableListOf<String>()
            RenewingSpeech(ports(world, lines, SpeechGate { emptyList() }) { currentTime })
                .transcribe(FakeSpeechWorld.packets(MINUTE_PACKETS))
                .toList()
            assertEquals(0, world.streams.sumOf { it.pcm.size }, "held audio reached the provider")
            // key 1 opens at 300 ms, key 2 at 37600 ms (renewal 8 s before the 45 s cap): one keepalive per 10 s each
            val expected = listOf(listOf(10_300L, 20_300L, 30_300L), listOf(47_600L, 57_600L))
            assertEquals(expected, world.streams.map { it.keepalives.toList() })
            assertTrue(lines.endLine().contains(" bytes=0 keepalives=5 "), lines.endLine())
        }

    @Test
    fun `speech after noise passes with the pre-roll the gate held, in order, and nothing of the noise before it`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            val lines = mutableListOf<String>()
            val offered = mutableListOf<ByteArray>()
            val held = ArrayDeque<ByteArray>()
            val gate =
                SpeechGate { pcm ->
                    offered += pcm
                    when {
                        offered.size < OPEN_AT -> {
                            held.addLast(pcm)
                            if (held.size > PRE_ROLL) held.removeFirst()
                            emptyList()
                        }

                        offered.size == OPEN_AT -> {
                            held.toList() + listOf(pcm)
                        }

                        else -> {
                            listOf(pcm)
                        }
                    }
                }
            RenewingSpeech(ports(world, lines, gate) { currentTime })
                .transcribe(FakeSpeechWorld.packets(PACKETS))
                .toList()
            val got = world.streams.flatMap { it.pcm }
            val want = offered.drop(OPEN_AT - 1 - PRE_ROLL)
            assertEquals(want.size, got.size)
            assertTrue(want.indices.all { want[it] === got[it] }, "the pre-roll and the speech arrive in order")
        }

    private companion object {
        private const val PACKETS = 100
        private const val MINUTE_PACKETS = 600
        private const val FRAMES_PER_PACKET = 5
        private const val OPEN_AT = 201
        private const val PRE_ROLL = 40
    }
}
