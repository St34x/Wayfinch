// SPDX-License-Identifier: Apache-2.0 AND MIT
// The start/end logic is ported from Silero VAD's official Java example `SlieroVadDetector.java` (MIT, Copyright (c)
// 2020-present Silero Team), examples/java-example; see THIRD_PARTY_NOTICES.md. Changes: the model is a port
// ([VadModel]), times are counted in windows, and speech must last [VadSettings.minSpeechMs] before it starts.
package app.hudcompanion.audio.vad

/** One Silero window: 512 samples of 16 kHz PCM as floats in -1..1 (32 ms). */
public interface VadModel {
    /** The speech probability (0..1) of [window]; the model keeps its recurrent state between calls. */
    public fun probability(window: FloatArray): Float

    /** Forgets the recurrent state (a new stream). */
    public fun reset()
}

/** A change of the detector's state: speech started, or speech ended after the hangover. */
public enum class VadEvent { START, END }

/**
 * The gate's numbers (settings `voice.vad_*`; defaults from Silero (0.5 / 0.35), Silero and Mentra (250 ms) and
 * LiveKit (pre-roll, hangover)): speech starts when the probability stays at or above [openThreshold] for
 * [minSpeechMs]; it ends when it stayed below [closeThreshold] for [hangoverMs] with no window back at [openThreshold]
 * (Silero `neg_threshold`); [preRollMs] of audio held before the start goes out first.
 */
public data class VadSettings(
    val openThreshold: Float = 0.5f,
    val closeThreshold: Float = 0.35f,
    val minSpeechMs: Int = 250,
    val hangoverMs: Int = 600,
    val preRollMs: Int = 800,
)

/** Silero's stream detector over one [VadModel]: [accept] one window, get [VadEvent.START], [VadEvent.END] or null. */
public class VadDetector(
    private val model: VadModel,
    private val settings: VadSettings,
) {
    private val minSpeechSamples = settings.minSpeechMs * SAMPLES_PER_MS
    private val hangoverSamples = settings.hangoverMs * SAMPLES_PER_MS
    private var triggered = false
    private var speechSamples = 0
    private var silenceSamples = -1

    /** Runs the model on [window] ([WINDOW_SAMPLES] floats) and returns the state change it caused, if any. */
    public fun accept(window: FloatArray): VadEvent? {
        val p = model.probability(window)
        return if (triggered) whileSpeech(p) else whileQuiet(p)
    }

    /** Back to no speech with a fresh model state. */
    public fun reset() {
        model.reset()
        triggered = false
        speechSamples = 0
        silenceSamples = -1
    }

    private fun whileQuiet(p: Float): VadEvent? {
        speechSamples = if (p >= settings.openThreshold) speechSamples + WINDOW_SAMPLES else 0
        if (speechSamples == 0 || speechSamples < minSpeechSamples) return null
        triggered = true
        speechSamples = 0
        silenceSamples = -1
        return VadEvent.START
    }

    /** Silero's `tempEnd`: set at the first window below the close threshold, cleared by one at the open threshold. */
    private fun whileSpeech(p: Float): VadEvent? {
        silenceSamples =
            when {
                p >= settings.openThreshold -> -1
                silenceSamples >= 0 -> silenceSamples + WINDOW_SAMPLES
                p < settings.closeThreshold -> 0
                else -> -1
            }
        if (silenceSamples < 0 || silenceSamples < hangoverSamples) return null
        triggered = false
        silenceSamples = -1
        return VadEvent.END
    }

    public companion object {
        /** Silero's window at 16 kHz (`SlieroVadOnnxModel`: 512 samples, plus a 64-sample context inside the model). */
        public const val WINDOW_SAMPLES: Int = 512

        /** 16 kHz: the glasses' LC3 stream decodes to 16 kHz mono s16. */
        private const val SAMPLES_PER_MS: Int = 16
    }
}
