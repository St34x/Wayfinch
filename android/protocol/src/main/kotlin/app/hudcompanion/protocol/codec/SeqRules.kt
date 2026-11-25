// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

private const val WELCOME = "welcome"
private const val ERROR = "error"

/**
 * S→D-only types outside the outbox numbering, never a `seq`: `agent.status` and `reply.channel` are ephemeral, never
 * replayed; `voice.token` is a one-capture secret, never stored or replayed; `weather.current` and
 * `weather.unavailable` are live answers to one `weather.request`.
 */
private val UNNUMBERED =
    setOf(WELCOME, "agent.status", "reply.channel", "voice.token", "weather.current", "weather.unavailable")

/** `seq` by direction (`protocol/README.md`, Delivery), seen from the phone's side. */
internal fun seqRule(frame: ReadFrame): CodecResult.Refused? =
    when {
        frame.direction !in typeDirections[frame.type].orEmpty() -> refused(wrongWayCode(frame), "type")
        frame.direction == Direction.D2S -> deviceSeqRule(frame)
        incomingSeqFits(frame) -> null
        else -> refused(RefusalCode.INVALID_FRAME, "seq")
    }

/**
 * A type that does not travel this way. From the device a numbered frame is a `seq` fault, except `welcome`,
 * `agent.status` and `voice.token` (the `UNNUMBERED` types), which the schema forbids to carry a `seq`
 * (`invalid_frame`) and which without one are a `seq` fault (the server's codes).
 */
private fun wrongWayCode(frame: ReadFrame): RefusalCode {
    val numbered = frame.envelope.seq != null
    val seqFault = if (frame.type in UNNUMBERED) !numbered else numbered
    return if (frame.direction == Direction.D2S && seqFault) RefusalCode.INVALID_SEQ else RefusalCode.INVALID_FRAME
}

/** The device never numbers a frame; on an `error` that is the one `seq` fault, on any other type a schema fault. */
private fun deviceSeqRule(frame: ReadFrame): CodecResult.Refused? {
    val code = if (frame.type == ERROR) RefusalCode.INVALID_SEQ else RefusalCode.INVALID_FRAME
    return refused(code, "seq").takeIf { frame.envelope.seq != null }
}

/**
 * The server numbers the types only it sends (not `welcome`, `agent.status` or `voice.token`), never `ping`, `pong`,
 * `welcome`, `agent.status` or `voice.token`; an `error` may be.
 */
private fun incomingSeqFits(frame: ReadFrame): Boolean {
    val numbered = typeDirections[frame.type] == setOf(Direction.S2D) && frame.type !in UNNUMBERED
    return frame.type == ERROR || (frame.envelope.seq != null) == numbered
}
