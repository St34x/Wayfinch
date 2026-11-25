// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.RefusalCode
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.ErrorBody
import app.hudcompanion.protocol.generated.PingBody
import app.hudcompanion.protocol.generated.ReplyChannelBody
import app.hudcompanion.protocol.generated.VoiceTokenBody
import app.hudcompanion.protocol.generated.WeatherCurrentBody
import app.hudcompanion.protocol.generated.WeatherUnavailableBody
import app.hudcompanion.protocol.generated.WelcomeBody

/** Why the phone ended a connection itself; the log names only [word] (and a codec refusal's wire name). */
public enum class EndReason(
    public val word: String,
) {
    NOT_WELCOMED("not_welcomed"),
    SECOND_WELCOME("second_welcome"),
    OVER_MAX_FRAME("over_max_frame"),
    FRAME_REFUSED("frame_refused"),
    BINARY_FRAME("binary_frame"),
    BACKLOG_FULL("backlog_full"),
    SEND_REFUSED("send_refused"),
    SEQ_ORDER("seq_order"),
    WELCOME_TIMEOUT("welcome_timeout"),
}

/** What one received text frame asks the connection to do. */
internal sealed interface Step {
    /** The connection's `welcome`: taken by connection state, never acked, never de-duplicated. */
    data class Welcomed(
        val welcome: WelcomeBody,
    ) : Step

    /** A numbered frame above the delivered floor: hand it on through [SessionCore.handOff]. */
    data class Deliver(
        val frame: Envelope,
        val seq: Long,
    ) : Step

    /** A `ping`: answer `pong`. */
    data object Pong : Step

    /** Nothing to do: a replayed `seq` at or below the floor, a `pong`, an `error` without `seq` but a lane one. */
    data object Skip : Step

    /** A numberless `error` `lane_forbidden` or `lane_unrouted` naming the `msg.in` [id] in its `corr` (item 10). */
    data class LaneRefused(
        val id: String,
        val code: String,
    ) : Step

    /**
     * A `voice.token` (T1.445; the codec refuses one with a `seq`): handed to the voice lane only, never to the inbox.
     * Not a data class: its `toString` prints no field (the generated grant redacts its token too).
     */
    class VoiceToken(
        val frame: Envelope,
    ) : Step

    /** A `weather.current` or `weather.unavailable` (WEATHER-PHONE; no `seq`): to the weather lane only. */
    class Weather(
        val frame: Envelope,
    ) : Step

    /**
     * A `reply.channel` (protocol level 3; the codec refuses one with a `seq`) or a numberless `error`
     * `reply_channel_unavailable` with a `corr`: to the reply-channel lane only, never to the inbox.
     */
    class ReplyChannel(
        val frame: Envelope,
    ) : Step

    data class End(
        val reason: EndReason,
        val refusal: RefusalCode? = null,
    ) : Step

    /** A frame before the `welcome`: read no more, close `1002`; the server's close or the deadline ends it. */
    data class Refuse(
        val reason: EndReason,
    ) : Step
}

/**
 * The delivered floor across connections: the highest `seq` handed on, the `lastAckedSeq` of the next `hello` and the
 * `upToSeq` of the next `ack`. It rises only after a successful hand-off, so neither names a frame that is not in the
 * inbox, and a frame at or below it is never handed on twice (SAT-PL-60).
 */
public class SeqFloor(
    start: Long,
) {
    @Volatile
    private var value = start

    /** Read without the monitor: a reader never waits for a hand-off in progress and sees the floor before it. */
    public val seq: Long get() = value

    /**
     * Checks, hands on and raises in one step (security F7): null when [seq] is at or below the floor (skip it), else
     * [send]'s result, and the floor becomes [seq] only when that is true. [send] runs under this floor's monitor, so
     * it must not block or wait for another thread (`Channel.trySend`).
     */
    @Synchronized
    internal fun handOff(
        seq: Long,
        send: () -> Boolean,
    ): Boolean? = if (seq <= value) null else send().also { if (it) value = seq }
}

/**
 * The protocol rules of one connection, without OkHttp (T1.24b): the first frame after `hello` must be the `welcome`
 * (by connection state; it has no `seq`), anything else before it is refused unprocessed. After it, a frame
 * over the `welcome`'s `maxFrame` ends the connection before [decode] sees it (SAT-PL-61). Numbered frames start at
 * the `welcome`'s `resumeFrom` and only rise (gaps are legal); any other order ends the connection (`seq_order`)
 * with the floor unchanged. Those above [floor] are delivered, the others skipped. Every frame is read through
 * [decode] only (T1.18a `decodeIncoming`).
 */
internal class SessionCore(
    private val floor: SeqFloor,
    private val decode: (String) -> CodecResult<Envelope>,
) {
    @Volatile
    private var welcome: WelcomeBody? = null
    private var lastSeq: Long? = null
    private var ackedUpTo = floor.seq

    val welcomed: Boolean get() = welcome != null

    /** Whether a `msg.in` may name [lane]: null (the server's home lane) or one of this connection's welcome lanes. */
    fun allows(lane: String?): Boolean = lane == null || welcome?.lanes?.contains(lane) == true

    fun onText(text: String): Step {
        val max = welcome?.limits?.maxFrame
        if (max != null && utf8Size(text, max) > max) return Step.End(EndReason.OVER_MAX_FRAME)
        return when (val read = decode(text)) {
            is CodecResult.Refused -> Step.End(EndReason.FRAME_REFUSED, read.code)
            is CodecResult.Ok -> onFrame(read.value)
        }
    }

    /** Hands [step] on with [send] and raises the floor in one step ([SeqFloor.handOff]): null to skip it. */
    fun handOff(
        step: Step.Deliver,
        send: () -> Boolean,
    ): Boolean? = floor.handOff(step.seq, send)

    /** The `upToSeq` of the next `ack`, or null when the server already knows the floor (the `hello` told it). */
    @Synchronized
    fun ackDue(): Long? {
        val up = floor.seq
        if (up <= ackedUpTo) return null
        ackedUpTo = up
        return up
    }

    private fun onFrame(frame: Envelope): Step {
        val body = frame.body
        val seq = frame.seq
        val taken = welcome
        return when {
            taken == null && body is WelcomeBody -> Step.Welcomed(body).also { welcome = body }
            taken == null -> Step.Refuse(EndReason.NOT_WELCOMED)
            body is WelcomeBody -> Step.End(EndReason.SECOND_WELCOME)
            body is PingBody -> Step.Pong
            seq == null -> numberless(frame)
            else -> numbered(frame, seq, taken.resumeFrom)
        }
    }

    /**
     * A frame without `seq` after the `welcome`: a `voice.token` (the codec refuses one with `seq`), a weather answer
     * (WEATHER-PHONE), a `reply.channel` (protocol level 3) or a refusal.
     */
    private fun numberless(frame: Envelope): Step =
        when (frame.body) {
            is VoiceTokenBody -> Step.VoiceToken(frame)
            is WeatherCurrentBody, is WeatherUnavailableBody -> Step.Weather(frame)
            is ReplyChannelBody -> Step.ReplyChannel(frame)
            else -> laneRefusal(frame) ?: Step.Skip
        }

    private fun laneRefusal(frame: Envelope): Step? {
        val code = (frame.body as? ErrorBody)?.code
        val corr = frame.corr
        return when {
            code == null || corr == null -> null
            code in LANE_CODES -> Step.LaneRefused(corr, code)
            code == REPLY_CHANNEL_UNAVAILABLE -> Step.ReplyChannel(frame)
            else -> null
        }
    }

    /** The first numbered frame is `resumeFrom`, each later one is above the one before (security F5). */
    private fun numbered(
        frame: Envelope,
        seq: Long,
        resumeFrom: Long,
    ): Step {
        val previous = lastSeq
        val inOrder = if (previous == null) seq == resumeFrom else seq > previous
        if (!inOrder) return Step.End(EndReason.SEQ_ORDER)
        lastSeq = seq
        return if (seq <= floor.seq) Step.Skip else Step.Deliver(frame, seq)
    }

    /** UTF-8 bytes of [text]; a text longer than [max] UTF-16 units is over [max] without being encoded. */
    private fun utf8Size(
        text: String,
        max: Long,
    ): Long = if (text.length > max) max + 1 else text.encodeToByteArray().size.toLong()
}

/** The numberless `error` codes that refuse one `msg.in` lane (T1.24h, item 10). */
private val LANE_CODES = setOf("lane_forbidden", "lane_unrouted")

/** The numberless `error` code that refuses one `reply.channel.set` (protocol level 3). */
private const val REPLY_CHANNEL_UNAVAILABLE = "reply_channel_unavailable"
