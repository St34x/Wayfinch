// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.audio.vad.SileroOnnx
import app.hudcompanion.audio.vad.VadDetector
import app.hudcompanion.audio.vad.VadEvent
import app.hudcompanion.audio.vad.VadSettings
import app.hudcompanion.core.settings.SettingKeys
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TAG = "VVSDEVICE"
private const val PERCENT = 100f
private const val NANOS_PER_MS = 1_000_000L
private const val SILENT_WINDOWS = 100
private const val TONE_SECONDS = 10
private const val SAMPLE_RATE = 16_000

/** A 500 Hz square wave at 16 kHz: 16 samples up, 16 down. */
private const val HALF_PERIOD = 16

/** Full scale, the loudest the glasses' s16 stream gives after [app.hudcompanion.audio.vad.PcmFrameAssembler]. */
private const val LOUD = 1f

/**
 * The real Silero model (`silero_vad.onnx` from the APK's assets, merged from `:audio`) in ONNX Runtime on the device;
 * the JVM tests cannot run it (no ONNX Runtime native library there). The session opens in one call (its time goes to
 * logcat with the tag [TAG]); 100 windows of digital silence stay below the close threshold of `voice.vad_close_pct`
 * and never start speech; a loud square wave of 10 s runs without a crash with a probability in 0..1 for every window.
 * This is not his voice and not street noise: those are the operator's device test.
 */
class SileroGateDeviceTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    private fun modelBytes(): ByteArray = target.assets.open(SileroOnnx.MODEL_ASSET).use { it.readBytes() }

    @Test
    fun theShippedModelOpensInOneCall() {
        val bytes = modelBytes()
        val start = System.nanoTime()
        val silero = SileroOnnx.open(bytes)
        val openMs = (System.nanoTime() - start) / NANOS_PER_MS
        silero.use {
            val p = it.model().probability(FloatArray(VadDetector.WINDOW_SAMPLES))
            println("$TAG open_ms=$openMs model_bytes=${bytes.size} first_p=$p")
            assertTrue("probability of the first window: $p", p in 0f..1f)
        }
    }

    @Test
    fun digitalSilenceStaysBelowTheCloseThresholdAndNeverStartsSpeech() {
        val close = SettingKeys.VOICE_VAD_CLOSE_PCT.default / PERCENT
        val silence = FloatArray(VadDetector.WINDOW_SAMPLES)
        SileroOnnx.open(modelBytes()).use { silero ->
            val model = silero.model()
            val p = List(SILENT_WINDOWS) { model.probability(silence) }
            val detector = VadDetector(silero.model(), VadSettings())
            val events = List(SILENT_WINDOWS) { detector.accept(silence) }
            println("$TAG silence windows=${p.size} max_p=${p.max()} close=$close")
            assertTrue("silence reached the close threshold $close: max ${p.max()}", p.all { it < close })
            assertTrue("speech started on silence: $events", events.none { it == VadEvent.START })
        }
    }

    @Test
    fun aLoudSquareWaveOfTenSecondsGivesAProbabilityInZeroToOneEveryWindow() {
        val size = VadDetector.WINDOW_SAMPLES
        val windows = (TONE_SECONDS * SAMPLE_RATE + size - 1) / size
        SileroOnnx.open(modelBytes()).use { silero ->
            val model = silero.model()
            val detector = VadDetector(silero.model(), VadSettings())
            val start = System.nanoTime()
            val p = List(windows) { model.probability(squareWindow(it)) }
            val events = List(windows) { detector.accept(squareWindow(it)) }.filterNotNull()
            val ms = (System.nanoTime() - start) / NANOS_PER_MS
            println("$TAG square windows=$windows min_p=${p.min()} max_p=${p.max()} events=$events run_ms=$ms")
            assertTrue("a probability outside 0..1: ${p.filterNot { it in 0f..1f }}", p.all { it in 0f..1f })
        }
    }

    /** Window [k] of the square wave, continuous over the window borders. */
    private fun squareWindow(k: Int): FloatArray {
        val size = VadDetector.WINDOW_SAMPLES
        return FloatArray(size) { i -> if ((k * size + i) / HALF_PERIOD % 2 == 0) LOUD else -LOUD }
    }
}
