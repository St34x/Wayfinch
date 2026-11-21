// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.FakeLc3Decoder
import app.hudcompanion.audio.Lc3Decoder
import app.hudcompanion.audio.vad.SileroOnnx
import app.hudcompanion.audio.vad.VadDetector
import app.hudcompanion.audio.vad.VadModel
import app.hudcompanion.audio.vad.VadSettings
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStorage
import app.hudcompanion.core.settings.SettingsStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The Silero noise gate in the speech seam, with a scripted model (the real model runs in the instrumented test).
 * Script: windows 0-99 noise (p 0.1), 100-199 speech (p 0.9), then noise. A window is 512 samples, a frame 160, so
 * window k ends in frame ceil(512 (k + 1) / 160): speech starts on window 107 (8 windows = 256 ms >= 250 ms) = frame
 * 346, it ends on window 219 (19 windows = 608 ms >= the 600 ms hangover) = frame 704.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VadSpeechGateTest {
    private class Scripted : VadModel {
        private var n = 0

        override fun probability(window: FloatArray): Float = if (n++ in 100..199) 0.9f else 0.1f

        override fun reset() = Unit
    }

    private val lines = mutableListOf<String>()

    private fun gate(): SpeechGate =
        VadSpeechGate(VadDetector(Scripted(), VadSettings()), VadSettings()) { lines += it }

    private fun frame(n: Int) = ByteArray(Lc3Decoder.PCM_BYTES_PER_FRAME) { n.toByte() }

    @Test
    fun `noise is held, speech goes out with 800 ms of pre-roll, the hangover passes and then nothing`() {
        val gate = gate()
        val frames = (1..900).map { frame(it) }
        val out = frames.map { gate.offer(it) }
        assertTrue(out.take(345).all { it.isEmpty() }, "noise reached the provider")
        val opened = out[345]
        assertEquals(81, opened.size, "80 frames of pre-roll and the frame that opened the gate")
        assertTrue(opened.indices.all { opened[it] === frames[265 + it] }, "the pre-roll goes out in order")
        assertTrue((346..703).all { out[it].size == 1 && out[it][0] === frames[it] }, "speech and hangover pass")
        assertTrue(out.drop(704).all { it.isEmpty() }, "after the hangover nothing passes")
        val want =
            listOf(
                "vad: open at_ms=3460 pre_roll_ms=800",
                "vad: close at_ms=7040 open_ms=3590 hangover_ms=600",
            )
        assertEquals(want, lines)
    }

    @Test
    fun `end of turn with the gate on - the provider sees only the gated audio, its end comes, then keepalives`() =
        runTest {
            val world = FakeSpeechWorld({ currentTime })
            world.endAtTotal = SENT // Soniox endpointing on the speech and its 600 ms of trailing silence
            val ports =
                SpeechPorts(world.keys, world.opener, { FakeLc3Decoder() }, NativeAiEnv({ currentTime }))
                    .also { it.gate = { gate() } }
            val events = RenewingSpeech(ports).transcribe(FakeSpeechWorld.packets(300)).toList()
            assertEquals(SENT, world.streams.sumOf { it.pcm.size }, "only the pre-roll, the speech and the hangover")
            assertEquals(1, events.count { it == SttEvent.EndOfUtterance }, "the provider's end of utterance came")
            val keepalives = world.streams.flatMap { it.keepalives }
            assertEquals(1, keepalives.size, "one keepalive in the 15.9 s after the gate closed")
            assertTrue(keepalives.single() >= 24_100L, "a keepalive only after 10 s with nothing sent")
        }

    @Test
    fun `the setting off gives the pass-through gate and never loads the model`() {
        val silero = lazy { Result.failure<SileroOnnx>(IllegalStateException("not reached")) }
        val gate = speechGateOf(store(SettingKeys.VOICE_VAD_SILERO.name to "false"), silero) { lines += it }
        assertSame(passThroughGate, gate)
        assertFalse(silero.isInitialized())
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `a model or runtime that does not load falls back to the pass-through gate with one log line`() {
        val silero = lazy { Result.failure<SileroOnnx>(UnsatisfiedLinkError("no libonnxruntime")) }
        val gate = speechGateOf(store(), silero) { lines += it }
        assertSame(passThroughGate, gate)
        assertEquals(listOf("vad: silero unavailable error=UnsatisfiedLinkError; gate pass-through"), lines)
    }

    private fun store(vararg values: Pair<String, String>): SettingsStore =
        SettingsStore(MapStorage(values.toMap(mutableMapOf())), SettingsLog {})

    /** The settings file as a map (the storage of `NativeAiTimingTest`). */
    private class MapStorage(
        private val map: MutableMap<String, String>,
    ) : SettingsStorage {
        override fun read(name: String): String? = map[name]

        override fun write(
            name: String,
            text: String,
        ) {
            map[name] = text
        }
    }

    private companion object {
        /** Frames 266 to 704: 80 of pre-roll, the opening frame, speech and the hangover up to the closing frame. */
        private const val SENT = 439
    }
}
