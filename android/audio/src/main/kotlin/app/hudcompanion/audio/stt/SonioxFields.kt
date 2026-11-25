// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

internal object SonioxFields {
    const val AUDIO_FORMAT = "audio_format"
    const val AUDIO_FORMAT_PCM_S16LE = "pcm_s16le"
    const val SAMPLE_RATE = "sample_rate"
    const val SAMPLE_RATE_HZ = 16000
    const val NUM_CHANNELS = "num_channels"
    const val CHANNELS = 1
    const val MODEL = "model"
    const val LANGUAGE_HINTS = "language_hints"
    const val ENABLE_LANGUAGE_IDENTIFICATION = "enable_language_identification"
    const val ENABLE_ENDPOINT_DETECTION = "enable_endpoint_detection"
    const val MAX_ENDPOINT_DELAY_MS = "max_endpoint_delay_ms"

    const val TYPE = "type"
    const val TYPE_FINALIZE = "finalize"
    const val TYPE_KEEPALIVE = "keepalive"
    const val TYPE_PING = "ping"
    const val ID = "id"

    const val TOKENS = "tokens"
    const val TEXT = "text"
    const val IS_FINAL = "is_final"
    const val FINISHED = "finished"
    const val ERROR_CODE = "error_code"
    const val TOKEN_END = "<end>"
    const val TOKEN_FIN = "<fin>"

    val DEFAULT_LANGUAGE_HINTS = listOf("ru", "uk", "en", "fr")

    const val MAX_FRAME_CHARS = 65536
    const val MAX_JSON_DEPTH = 8
}
