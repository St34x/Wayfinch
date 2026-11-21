// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.Lc3Decoder
import app.hudcompanion.audio.vad.PcmFrameAssembler
import app.hudcompanion.audio.vad.SileroOnnx
import app.hudcompanion.audio.vad.VadDetector
import app.hudcompanion.audio.vad.VadEvent
import app.hudcompanion.audio.vad.VadSettings
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore

/**
 * The Silero VAD noise gate (VOICE-VAD-SILERO) in the one [SpeechGate] seam: each decoded 10 ms frame goes into
 * 512-sample windows ([PcmFrameAssembler]) for the [VadDetector]; while no speech is detected the frame is held in a
 * pre-roll of [VadSettings.preRollMs] and nothing goes to the provider (the stream gets keepalives, `RenewingSpeech`);
 * at the start of speech the pre-roll and the frame go out, every frame after it goes out until the detector's end
 * (the hangover included, so Soniox endpointing sees the speech and its trailing silence). One gate per window; not
 * thread-safe. Log lines carry counts and times only, never audio.
 */
internal class VadSpeechGate(
    private val detector: VadDetector,
    private val settings: VadSettings,
    private val trace: (String) -> Unit,
) : SpeechGate {
    private val assembler = PcmFrameAssembler()
    private val preRoll = ArrayDeque<ByteArray>()
    private val preRollFrames = settings.preRollMs / FRAME_MS
    private var open = false
    private var frames = 0L
    private var openedAt = 0L

    override fun offer(pcm: ByteArray): List<ByteArray> {
        frames++
        var event: VadEvent? = null
        assembler.push(pcm) { window -> detector.accept(window)?.let { event = it } }
        return when {
            !open && event == VadEvent.START -> opened(pcm)
            open && event == VadEvent.END -> closed(pcm)
            open -> listOf(pcm)
            else -> held(pcm)
        }
    }

    private fun opened(pcm: ByteArray): List<ByteArray> {
        open = true
        openedAt = frames
        val out = preRoll.toList() + listOf(pcm)
        preRoll.clear()
        trace("vad: open at_ms=${frames * FRAME_MS} pre_roll_ms=${(out.size - 1) * FRAME_MS}")
        return out
    }

    /** The frame that ends the hangover still goes out; the next one is held. */
    private fun closed(pcm: ByteArray): List<ByteArray> {
        open = false
        val openMs = (frames - openedAt + 1) * FRAME_MS
        trace("vad: close at_ms=${frames * FRAME_MS} open_ms=$openMs hangover_ms=${settings.hangoverMs}")
        return listOf(pcm)
    }

    private fun held(pcm: ByteArray): List<ByteArray> {
        preRoll.addLast(pcm)
        while (preRoll.size > preRollFrames) preRoll.removeFirst()
        return emptyList()
    }

    private companion object {
        /** 16 kHz mono s16 = 32 bytes a millisecond; one decoded LC3 frame (320 bytes) = 10 ms. */
        private const val BYTES_PER_MS = 32
        private const val FRAME_MS = Lc3Decoder.PCM_BYTES_PER_FRAME / BYTES_PER_MS
    }
}

/**
 * The window's gate from the settings (asked once per window): `voice.vad_silero` off = [passThroughGate]; on = a
 * [VadSpeechGate] with a fresh model state over the process's [silero] session and the `voice.vad_*` numbers. When the
 * model or ONNX Runtime did not load (a sha256 mismatch included), the window falls back to [passThroughGate] with one
 * log line naming the error class.
 */
internal fun speechGateOf(
    store: SettingsStore,
    silero: Lazy<Result<SileroOnnx>>,
    trace: (String) -> Unit,
): SpeechGate {
    if (!store.get(SettingKeys.VOICE_VAD_SILERO)) return passThroughGate
    val settings =
        VadSettings(
            openThreshold = store.get(SettingKeys.VOICE_VAD_OPEN_PCT) / PERCENT,
            closeThreshold = store.get(SettingKeys.VOICE_VAD_CLOSE_PCT) / PERCENT,
            minSpeechMs = store.get(SettingKeys.VOICE_VAD_MIN_SPEECH_MS),
            hangoverMs = store.get(SettingKeys.VOICE_VAD_HANGOVER_MS),
            preRollMs = store.get(SettingKeys.VOICE_VAD_PRE_ROLL_MS),
        )
    return silero.value.fold(
        onSuccess = { VadSpeechGate(VadDetector(it.model(), settings), settings, trace) },
        onFailure = {
            trace("vad: silero unavailable error=${it.javaClass.simpleName}; gate pass-through")
            passThroughGate
        },
    )
}

private const val PERCENT = 100f
