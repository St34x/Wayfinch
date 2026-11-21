// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope

/**
 * T1.445 `voice.token` frames as the server sends them (plugin `voice_session.py`: same `sessionId`, `corr` = the
 * request's id, no `seq`). [TOKEN] is a canary built at run time, so a leak search finds exactly it.
 */
object VoiceFixture {
    const val TOKEN = "QA" + "PROBE-" + "445a" + "-voicegrant"
    const val ENDPOINT = "wss://stt-rt.eu.soniox.com/transcribe-websocket"
    private const val HEAD = """{"v":1,"id":"01JABCDEFGHJKMNPQRSTVWXYZ2","ts":"2026-11-14T10:00:00Z","""

    /** The `id` (first key of an encoded envelope) and the `sessionId` of a sent `voice.session`. */
    val ID = Regex(""""id":"([0-9A-Z]{26})"""")
    val SESSION_ID = Regex(""""sessionId":"([0-9A-Z]{26})"""")

    fun grantText(
        sessionId: String,
        corr: String?,
    ): String =
        head(corr) + """"type":"voice.token","body":{"sessionId":"$sessionId","grant":{"provider":"soniox",""" +
            """"endpoint":"$ENDPOINT","token":"$TOKEN","expiresAt":"2026-11-14T10:01:00Z","sessionCapS":35,""" +
            """"config":{"model":"stt-rt-v6","endpointDetection":true}}}}"""

    fun refusedText(
        sessionId: String,
        corr: String?,
        reason: String,
    ): String =
        head(corr) + """"type":"voice.token","body":{"sessionId":"$sessionId","refused":{"reason":"$reason"}}}"""

    fun envelope(text: String): Envelope = (decodeIncoming(text) as CodecResult.Ok).value

    fun grant(
        sessionId: String,
        corr: String?,
    ): Envelope = envelope(grantText(sessionId, corr))

    /** A valid ULID, distinct per [n]. */
    fun id(n: Int): String = "01H" + "Z".repeat(ID_PAD) + "%03d".format(n)

    private fun head(corr: String?): String = HEAD + corr?.let { """"corr":"$it",""" }.orEmpty()

    private const val ID_PAD = 20
}
