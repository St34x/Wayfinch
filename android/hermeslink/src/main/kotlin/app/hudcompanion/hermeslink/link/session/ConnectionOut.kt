// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.MSG_IN_PART_BYTES
import app.hudcompanion.protocol.codec.msgInParts
import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.PongBody
import app.hudcompanion.protocol.revoke.RevocationSignal
import okhttp3.WebSocket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The sending half of a [LinkConnection]: `hello`, `pong`, `ack`, `msg.in` and `voice.session`, each through
 * `encodeOutgoing` only; a frame the codec refuses ends the connection ([endWith]) instead of going out. Nothing is
 * sent once [isEnded].
 */
internal class ConnectionOut(
    private val session: LinkSession,
    private val core: SessionCore,
    private val isEnded: () -> Boolean,
    private val endWith: (Step.End) -> Unit,
) {
    private val ackQueued = AtomicBoolean(false)

    @Volatile
    private var socket: WebSocket? = null

    fun attach(webSocket: WebSocket) {
        socket = webSocket
    }

    fun hello() = send(session.frames.hello(session.setup.hello, session.setup.floor.seq))

    fun pong() = send(session.frames.text(PongBody))

    /**
     * Hands [step]'s frame on once across connections; the floor rises only once it is in the inbox. A full inbox
     * leaves the floor and ends the connection unacked, so the server replays it later.
     */
    fun deliver(step: Step.Deliver) {
        val handed = core.handOff(step) { session.deliver(step.frame) } ?: return
        if (!handed) return endWith(Step.End(EndReason.BACKLOG_FULL))
        if (ackQueued.compareAndSet(false, true)) session.schedule(session.setup.ackDelay, ::flushAck)
    }

    /** The ack timer's turn: one `ack` with the delivered floor, if the server does not know it yet. */
    fun flushAck() {
        ackQueued.set(false)
        if (isEnded()) return
        core.ackDue()?.let { send(session.frames.ack(it)) }
    }

    /**
     * A `msg.in` or a `voice.session` goes out only while this connection is welcomed and not ended, with the envelope
     * [id] (the `corr` of a lane refusal or of the `voice.token`) and the envelope [lane] (null: the server's home
     * lane). Returns [id], or null when it did not go out.
     */
    fun sendWelcomed(
        body: Body,
        id: String = session.frames.newId(),
        lane: String? = null,
    ): String? {
        val webSocket = socket
        if (isEnded() || webSocket == null || !core.welcomed) return null
        val text = session.frames.text(body, id, lane)
        return id.takeIf { text is CodecResult.Ok && webSocket.send(text.value) }
    }

    /**
     * A `msg.in` of any length (T1.454): one frame, or consecutive parts ([msgInParts]) when the text is over
     * [MSG_IN_PART_BYTES], every part with the same [lane]. A [lane] that is not in this connection's `welcome.lanes`
     * is refused before any frame leaves ([LinkSend.LaneNotEnrolled]); the server still refuses a lane it does not
     * route (`lane_forbidden`, `lane_unrouted`). [LinkSend.Sent] names the first frame's id (the id a lane refusal or
     * an answer's `corr` names); [LinkSend.NotConnected] when no `welcome` is current or any part did not go out.
     */
    @Synchronized // two texts sent at once never interleave their parts
    fun sendText(
        body: MsgInBody,
        lane: String? = null,
    ): LinkSend {
        val refused =
            when {
                isEnded() || socket == null || !core.welcomed -> LinkSend.NotConnected
                !core.allows(lane) -> LinkSend.LaneNotEnrolled
                else -> null
            }
        if (refused != null) return refused
        val first = session.frames.newId()
        val all =
            msgInParts(body, first).withIndex().all { (i, part) ->
                sendWelcomed(part, if (i == 0) first else session.frames.newId(), lane) != null
            }
        return if (all) LinkSend.Sent(first) else LinkSend.NotConnected
    }

    fun close(code: Int = NORMAL_CLOSURE) {
        socket?.close(code, null)
    }

    fun cancel() {
        socket?.cancel()
    }

    private fun send(text: CodecResult<String>) {
        when {
            isEnded() -> Unit
            text is CodecResult.Ok -> socket?.send(text.value)
            text is CodecResult.Refused -> endWith(Step.End(EndReason.SEND_REFUSED, text.code))
        }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}

/** The log line of a failed attempt: the status, and for a `403` only whether it was marked (SAT-PL-65). */
internal fun failureLine(event: LinkEvent): String =
    when {
        event !is LinkEvent.Refused -> "link: lost"
        event.status != HTTP_FORBIDDEN -> "link: refused ${event.status}"
        event.signal == RevocationSignal.Revoked -> "link: refused ${event.status} marked"
        else -> "link: refused ${event.status} unmarked"
    }

private const val HTTP_FORBIDDEN = 403
