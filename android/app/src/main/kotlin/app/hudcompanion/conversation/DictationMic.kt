// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.annotation.SuppressLint
import android.app.Activity
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.SpeechSockets
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import app.hudcompanion.weather.MicAsk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.time.Duration

/**
 * The phone microphone (the only place the app builds a platform recorder): 16 kHz s16le mono PCM, the Soniox input
 * format, read in 10 ms frames while the flow is collected. Audio lives in RAM only: each read goes straight to the
 * speech stream, nothing is written to a file. [release] stops the recording at once (from the main thread, in the
 * callback that ends the dictation); the reading coroutine then frees the recorder.
 */
internal class DictationMic : DictationRecorder {
    @Volatile
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission") // reason: PhoneDictation starts the mic only after MicAsk saw the grant
    override fun packets(): Flow<ByteArray> =
        flow {
            val buffer = maxOf(AudioRecord.getMinBufferSize(RATE, CHANNEL, ENCODING), FRAME_BYTES * BUFFER_FRAMES)
            val made = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, CHANNEL, ENCODING, buffer)
            record = made
            try {
                if (made.state != AudioRecord.STATE_INITIALIZED) throw NativeAiException(NativeAiFailure.SPEECH)
                made.startRecording()
                val frame = ByteArray(FRAME_BYTES)
                while (currentCoroutineContext().isActive && record === made) {
                    val read = made.read(frame, 0, frame.size)
                    if (read <= 0) break
                    emit(frame.copyOf(read))
                }
            } finally {
                release()
                made.release()
            }
        }.flowOn(Dispatchers.IO)

    @Synchronized
    override fun release() {
        val made = record ?: return
        record = null
        if (made.recordingState == AudioRecord.RECORDSTATE_RECORDING) made.stop()
    }

    private companion object {
        const val RATE = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val FRAME_BYTES = 320 // 10 ms of 16 kHz s16le mono
        const val BUFFER_FRAMES = 10
    }
}

/** The composer's input as a [DictationField]: the dictation writes into its text, his edits are reported. */
internal class EditTextField(
    private val input: EditText,
) : DictationField {
    override val text: String get() = input.text.toString()
    override val cursor: Int? get() = input.selectionStart.takeIf { input.hasFocus() && it >= 0 }

    override fun replace(
        start: Int,
        end: Int,
        words: String,
    ) {
        input.text.replace(start, end, words)
    }
}

/**
 * The documented entry point of phone dictation. [build] binds a [PhoneDictation] to the composer's [EditText] on
 * [activity]: keys with origin `ptt` (renewals are followUp keys, waiting `voice.key_wait_ms`) over the link [linkOf]
 * returns at each key request (after a re-enrolment swap: the new key's link; no link running: no key), streams through
 * the one [SpeechSockets] opener (the four Soniox hosts only), PCM frames from [DictationMic], the filler filter of his
 * filler languages (read for every stream), the stop after silence of `voice.dictation_silence_s` (0 = Never). The
 * owner calls `tap`, `permission`, `stopForSend`, `background`, `linkLost` and `revoked` from the matching callbacks.
 */
internal class DictationWiring(
    private val linkOf: () -> HermesLink?,
    private val store: SettingsStore,
    private val env: NativeAiEnv,
) {
    fun build(
        activity: Activity,
        input: EditText,
        scope: CoroutineScope,
    ): PhoneDictation {
        val wait = { Duration.ofMillis(store.get(SettingKeys.VOICE_KEY_WAIT_MS).toLong()) }
        val retry = { env.timing.keyRetry() }
        val server =
            FollowingVoiceServer(linkOf) {
                HermesVoiceServer(it, env.trace, wait, VoiceSessionOrigin.PTT).also { s -> s.retryWith(retry) }
            }
        val fillers = VoiceFillers(store, env.trace)
        val streams = SocketSpeechStreams(SpeechSockets(trace = env.trace)) { env.timing.sttPingMs }
        val speech =
            SpeechPorts({ server.key(it) }, streams, { null }, env).also {
                it.frames = { PcmFrames }
                it.fillers = { fillers.current() }
            }
        val ports = DictationPorts(DictationMic(), RenewingSpeech(speech), MicAsk.port(activity), EditTextField(input))
        ports.silenceMs = { store.get(SettingKeys.VOICE_DICTATION_SILENCE_S) * MS_PER_S }
        val dictation = PhoneDictation(ports, env, scope)
        input.addTextChangedListener(Edits(dictation))
        return dictation
    }

    private class Edits(
        private val dictation: PhoneDictation,
    ) : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?,
            start: Int,
            count: Int,
            after: Int,
        ) = Unit

        override fun onTextChanged(
            s: CharSequence?,
            start: Int,
            before: Int,
            count: Int,
        ) = Unit

        override fun afterTextChanged(s: Editable?) = dictation.edited()
    }

    private companion object {
        const val MS_PER_S = 1_000L
    }
}
