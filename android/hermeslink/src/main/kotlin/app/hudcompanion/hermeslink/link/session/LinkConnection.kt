// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkEvents
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One WebSocket connection of a [LinkSession]. On OkHttp's `onOpen` it arms the `welcome` deadline
 * ([SessionSetup.welcomeTimeout]) and sends the `hello`; the link counts as connected only on the parsed `welcome`
 * ([Step.Welcomed]); the `welcome` and the deadline settle one flag, so exactly one of them wins, and the session
 * takes the `welcome` only while this is its live connection. Exactly one terminal [LinkEvent] leaves it: the first
 * of `onClosing`, `onClosed`, `onFailure` or its own end wins, later ones are ignored (T1.24e carry). A frame before
 * the `welcome` is refused: nothing after it is read, the phone closes `1002`, and the server's close (or the
 * deadline) is the terminal event. The log gets codes and fixed words only, never a close reason, a body or frame
 * text.
 */
internal class LinkConnection(
    private val session: LinkSession,
    private val core: SessionCore,
) : WebSocketListener() {
    private val ended = AtomicBoolean(false)

    /**
     * The `welcome` and the `welcome` deadline both compare-and-set it; exactly one of them wins (review T1.24b-r2).
     * The deadline's future cannot decide this: a running task still answers `cancel(false)` with true.
     */
    private val settled = AtomicBoolean(false)

    @Volatile
    private var refused = false

    @Volatile
    private var deadline: Future<*>? = null

    /** Nothing more is read once this connection ended or refused a frame. */
    private val closedForReading: Boolean get() = ended.get() || refused

    /** The sending half; it ends this connection through [end]. */
    val out: ConnectionOut = ConnectionOut(session, core, { closedForReading }) { end(it) }

    override fun onOpen(
        webSocket: WebSocket,
        response: Response,
    ) {
        out.attach(webSocket)
        session.log.line("link: upgrade ${response.code}")
        deadline =
            session.schedule(session.setup.welcomeTimeout) {
                if (settled.compareAndSet(false, true)) end(Step.End(EndReason.WELCOME_TIMEOUT))
            }
        out.hello()
    }

    @Suppress("CyclomaticComplexMethod") // reason: one branch per Step kind of the closed set, no logic in them
    override fun onMessage(
        webSocket: WebSocket,
        text: String,
    ) {
        if (closedForReading) return
        when (val step = core.onText(text)) {
            is Step.Welcomed -> welcomed(step)
            is Step.Deliver -> out.deliver(step)
            Step.Pong -> out.pong()
            Step.Skip -> Unit
            is Step.LaneRefused -> session.setup.events.laneRefused(step.id, step.code)
            is Step.VoiceToken -> session.setup.events.voiceToken(step.frame)
            is Step.Weather -> session.setup.events.weather(step.frame)
            is Step.ReplyChannel -> session.replyChannel(this, step.frame)
            is Step.End -> end(step)
            is Step.Refuse -> refuse(step)
        }
    }

    override fun onMessage(
        webSocket: WebSocket,
        bytes: ByteString,
    ) {
        if (!refused) end(Step.End(EndReason.BINARY_FRAME))
    }

    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        webSocket.close(NORMAL_CLOSURE, null)
        terminal(LinkEvent.Closed(code), "link: closed $code")
    }

    override fun onClosed(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) = terminal(LinkEvent.Closed(code), "link: closed $code")

    override fun onFailure(
        webSocket: WebSocket,
        t: Throwable,
        response: Response?,
    ) {
        if (ended.get()) return
        val event = LinkEvents.failure(t, response) // T1.393: the cause's type names a DNS or trust hop
        terminal(event, failureLine(event))
    }

    /** The `welcome` counts only if the deadline has not won [settled] first. */
    private fun welcomed(step: Step.Welcomed) {
        if (!settled.compareAndSet(false, true)) return
        deadline?.cancel(false)
        session.welcomed(this, step.welcome)
    }

    /** SAT-PL-60 before the `welcome`: the frame is not processed, the phone closes, the first close decides. */
    private fun refuse(step: Step.Refuse) {
        refused = true
        session.log.line("link: refused ${step.reason.word}")
        out.close(PROTOCOL_ERROR)
    }

    /** The phone ends the connection: the socket is cancelled, then one `Lost` (backoff, never a revocation signal). */
    private fun end(step: Step.End) {
        val refusal = step.refusal?.let { " ${it.wire}" }.orEmpty()
        terminal(LinkEvent.Lost, "link: ended ${step.reason.word}$refusal", out::cancel)
    }

    /** The connection's one terminal event; [first] (the phone's cancel) runs before the states and the owner hear. */
    private fun terminal(
        event: LinkEvent,
        line: String,
        first: () -> Unit = {},
    ) {
        if (!ended.compareAndSet(false, true)) return
        deadline?.cancel(false)
        first()
        session.log.line(line)
        session.ended(this, event)
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
        const val PROTOCOL_ERROR = 1002
    }
}
