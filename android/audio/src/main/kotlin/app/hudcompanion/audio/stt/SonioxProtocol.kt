// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

/** What the start message of one stream is built from (the grant's config); it holds no key or token. */
public data class SonioxStreamParams(
    val model: String,
    val languageHints: List<String> = emptyList(),
    val languageIdentification: Boolean = true,
    val maxEndpointDelayMs: Long? = null,
)

/** Client text frames of the Soniox real-time stream. The key goes in the upgrade header, never in these. */
public object SonioxProtocol {
    public fun startMessage(params: SonioxStreamParams): String {
        val hints = params.languageHints.ifEmpty { SonioxFields.DEFAULT_LANGUAGE_HINTS }
        val fields =
            mutableListOf(
                text(SonioxFields.AUDIO_FORMAT, SonioxFields.AUDIO_FORMAT_PCM_S16LE),
                raw(SonioxFields.SAMPLE_RATE, SonioxFields.SAMPLE_RATE_HZ),
                raw(SonioxFields.NUM_CHANNELS, SonioxFields.CHANNELS),
                text(SonioxFields.MODEL, params.model),
                raw(SonioxFields.LANGUAGE_HINTS, hints.joinToString(",", "[", "]") { quote(it) }),
                raw(SonioxFields.ENABLE_LANGUAGE_IDENTIFICATION, params.languageIdentification),
                raw(SonioxFields.ENABLE_ENDPOINT_DETECTION, true),
            )
        params.maxEndpointDelayMs?.let { fields += raw(SonioxFields.MAX_ENDPOINT_DELAY_MS, it) }
        return fields.joinToString(",", "{", "}")
    }

    public fun finalizeMessage(): String = "{" + text(SonioxFields.TYPE, SonioxFields.TYPE_FINALIZE) + "}"

    /**
     * Keeps a stream open while no audio is sent (docs.soniox.com/stt/rt/connection-keepalive, read by the Architect
     * 2026-11-18): without audio or this message for 20 s the provider ends the stream with 408 `request_timeout`.
     */
    public fun keepaliveMessage(): String = "{" + text(SonioxFields.TYPE, SonioxFields.TYPE_KEEPALIVE) + "}"

    /**
     * The liveness probe of a stream (docs.soniox.com/stt/rt/stream-reconnect, read in the research of 2026-11-24):
     * `{"type":"ping","id":n}`; the provider answers with a pong carrying the same id. Any frame it sends back proves
     * the socket alive, so the caller never has to parse the pong.
     */
    public fun pingMessage(id: Int): String =
        "{" + text(SonioxFields.TYPE, SonioxFields.TYPE_PING) + "," + raw(SonioxFields.ID, id) + "}"

    private fun text(
        name: String,
        value: String,
    ) = raw(name, quote(value))

    private fun raw(
        name: String,
        value: Any,
    ) = "${quote(name)}:$value"

    private fun quote(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when {
                c == '"' || c == '\\' -> out.append('\\').append(c)
                c < ' ' -> out.append("\\u").append(c.code.toString(HEX).padStart(HEX_DIGITS, '0'))
                else -> out.append(c)
            }
        }
        return out.append('"').toString()
    }

    private const val HEX = 16
    private const val HEX_DIGITS = 4
}
