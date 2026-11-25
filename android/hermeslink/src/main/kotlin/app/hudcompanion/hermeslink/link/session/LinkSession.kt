// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.hermeslink.link.state.LinkDecision
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkStates
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.ReplyChannelSetBody
import app.hudcompanion.protocol.generated.VoiceSessionBody
import app.hudcompanion.protocol.generated.WeatherRequestBody
import app.hudcompanion.protocol.generated.WelcomeBody
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.Duration
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

/**
 * What the session reports to its owner (the T1.24h facade): each [LinkDecision] with the [LinkEvent] it was taken on
 * (the owner's backoff call depends on the kind), and each `welcome` of the live connection. For one connection
 * the owner hears `welcomed` before its `decided`, or not at all. `welcomed` runs under the session's lock, so it may
 * not block or take a lock that is held around a [LinkSession] call. `decided` runs after [LinkStates.on], on the
 * thread that ended the connection (OkHttp's reader or writer, `link-timer` for the `welcome` deadline); when OkHttp
 * fails inside `open`, on `open`'s caller and still under the session's lock. So `decided` follows the same rule as
 * `welcomed` (no blocking, no lock held around a [LinkSession] call), and an `open` from another thread can come
 * between the two.
 */
public interface SessionEvents {
    public fun decided(
        decision: LinkDecision,
        event: LinkEvent,
    )

    public fun welcomed(welcome: WelcomeBody)

    /**
     * A numberless `error` with code `lane_forbidden` or `lane_unrouted` whose `corr` names the `msg.in` [id] that
     * [LinkSession.send] returned (T1.24h, item 10). Same rules as [decided]: never blocks.
     */
    public fun laneRefused(
        id: String,
        code: String,
    ): Unit = Unit

    /**
     * A `voice.token` of the welcomed connection (T1.445; no `seq`, never in [LinkSession.incoming]). [frame] holds a
     * secret: hand it to the voice lane only, never log or keep it. Same rules as [decided]: never blocks.
     */
    public fun voiceToken(frame: Envelope): Unit = Unit

    /**
     * A `weather.current` or `weather.unavailable` of the welcomed connection (WEATHER-PHONE; no `seq`, never in
     * [LinkSession.incoming]): for the weather lane. Same rules as [decided]: never blocks.
     */
    public fun weather(frame: Envelope): Unit = Unit

    /**
     * A `reply.channel` or an `error` `reply_channel_unavailable` of the live connection (protocol level 3; no `seq`,
     * never in [LinkSession.incoming]): for the reply-channel lane. Runs under the session's lock, as `welcomed`.
     */
    public fun replyChannel(frame: Envelope): Unit = Unit

    /**
     * The live connection ended (under the session's lock, before its [decided]): a frame of a later connection
     * never comes before it. Same rules as `welcomed`: never blocks.
     */
    public fun liveEnded(): Unit = Unit
}

/** Events nobody listens to. */
public object NoSessionEvents : SessionEvents {
    override fun decided(
        decision: LinkDecision,
        event: LinkEvent,
    ): Unit = Unit

    override fun welcomed(welcome: WelcomeBody): Unit = Unit
}

/**
 * The session's inputs: the `hello` fields, the delivered [floor], the owner's [events], the [ackDelay], and the
 * [welcomeTimeout] from OkHttp's `onOpen` within which the `welcome` must arrive (else the connection is lost).
 */
public data class SessionSetup(
    public val hello: HelloInfo,
    public val floor: SeqFloor,
    public val events: SessionEvents = NoSessionEvents,
    public val ackDelay: Duration = Duration.ofMillis(DEFAULT_ACK_DELAY_MS),
    public val welcomeTimeout: Duration = Duration.ofSeconds(DEFAULT_WELCOME_TIMEOUT_S),
)

/** The session's seams: the frame reader, how a socket is opened, and a wrapper around each timer task. */
internal class SessionIo(
    val decode: (String) -> CodecResult<Envelope> = ::decodeIncoming,
    val open: (LinkPlan.Connect, WebSocketListener) -> WebSocket = { plan, listener ->
        plan.client.newWebSocket(plan.request, listener)
    },
    val timed: (Runnable) -> Runnable = { it },
)

/**
 * The link's OkHttp WebSocket session (T1.24b; SAT-PL-60, 61, 65). At most one live connection; an attempt starts
 * only when [LinkStates.mayConnect] allows it, or on the re-enrol tap whose grant ([LinkStates.tryAgain]) it spends,
 * so [LinkStates.onConnected] (called on a parsed `welcome` only, on the reader thread in callback order) can end the
 * re-enrol state only after a granted attempt. Every connection feeds exactly one [LinkEvent] to [states]. Numbered
 * server frames reach [incoming] once each; the floor is acked after [SessionSetup.ackDelay], the `welcome` never.
 * One timer per session runs the acks and the `welcome` deadlines; its thread ends 1 s after the last of them.
 */
@Suppress("TooManyFunctions") // reason: sendVoice (T1.445), sendTo, sendWeather, sendReplyChannel; one action each
public class LinkSession internal constructor(
    private val states: LinkStates,
    internal val setup: SessionSetup,
    internal val log: SessionLog,
    private val io: SessionIo,
) {
    public constructor(states: LinkStates, setup: SessionSetup, log: SessionLog) : this(states, setup, log, SessionIo())

    internal val frames = OutgoingFrames()
    private val inbox = Channel<Envelope>(INBOX_CAPACITY)
    private val timer =
        ScheduledThreadPoolExecutor(1, ThreadFactory { Thread(it, "link-timer").apply { isDaemon = true } }).apply {
            setKeepAliveTime(1, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            removeOnCancelPolicy = true
        }
    private var live: LinkConnection? = null

    /**
     * The server's numbered frames (`msg.out` and the other S→D types), each once, in `seq` order. Collect on a
     * dispatcher, never `Dispatchers.Unconfined`: frames are handed on under the floor's monitor ([SeqFloor.handOff]),
     * and an unconfined collector would run its body there and hold up every other connection's hand-off.
     */
    public val incoming: Flow<Envelope> = inbox.receiveAsFlow()

    /**
     * An automatic attempt: false (no socket) unless [LinkStates.mayConnect] and no connection is live. [accepted] runs
     * under this lock once the attempt is made, before the connection's end can reach [LinkStates] (SEC N-3).
     */
    @Synchronized
    public fun open(
        plan: LinkPlan.Connect,
        accepted: () -> Unit = {},
    ): Boolean = (live == null && states.mayConnect() && start(plan)).also { if (it) accepted() }

    /** The re-enrol state's "Try again": false (no socket) unless no connection is live and the tap is granted. */
    @Synchronized
    public fun openAfterTap(
        plan: LinkPlan.Connect,
        accepted: () -> Unit = {},
    ): Boolean = (live == null && states.tryAgain() && start(plan)).also { if (it) accepted() }

    /** Sends a `msg.in` of any length (parts when over 2048 bytes); its first id, or null unless all of it went out. */
    public fun send(body: MsgInBody): String? = (sendTo(body, null) as? LinkSend.Sent)?.id

    /**
     * Sends a `msg.in` of any length to [lane] (null: the server's home lane; every part carries it). A lane that is
     * not in the live connection's `welcome.lanes` is refused before any frame leaves.
     */
    public fun sendTo(
        body: MsgInBody,
        lane: String?,
    ): LinkSend = synchronized(this) { live }?.out?.sendText(body, lane) ?: LinkSend.NotConnected

    /**
     * Sends a `voice.session` with the envelope [id] (the `corr` its `voice.token` must carry, T1.445): true only when
     * the live connection is welcomed and took it. Nothing is queued: a connection that is not live sends nothing.
     */
    internal fun sendVoice(
        body: VoiceSessionBody,
        id: String,
    ): Boolean = synchronized(this) { live }?.out?.sendWelcomed(body, id) != null

    /** Sends a `weather.request` with the envelope [id] (its answer's `corr`, WEATHER-PHONE); as [sendVoice]. */
    internal fun sendWeather(
        body: WeatherRequestBody,
        id: String,
    ): Boolean = synchronized(this) { live }?.out?.sendWelcomed(body, id) != null

    /** Sends a `reply.channel.set` with the envelope [id] (its refusal's `corr`, level 3); as [sendVoice]. */
    internal fun sendReplyChannel(
        body: ReplyChannelSetBody,
        id: String,
    ): Boolean = synchronized(this) { live }?.out?.sendWelcomed(body, id) != null

    /** Closes the live connection normally; its close still reaches [LinkStates] once. */
    public fun close() {
        synchronized(this) { live }?.out?.close()
    }

    /** Whether a connection is live: opened and its end not yet taken (T1.411: `retryNow()` leaves it alone). */
    @Synchronized
    internal fun isLive(): Boolean = live != null

    /** Sets `live` before the open (OkHttp may call `onFailure` inside `enqueue`); an open that throws clears it. */
    private fun start(plan: LinkPlan.Connect): Boolean {
        val connection = LinkConnection(this, SessionCore(setup.floor, io.decode))
        live = connection
        val socket = runCatching { io.open(plan, connection) }.onFailure { if (live === connection) live = null }
        connection.out.attach(socket.getOrThrow())
        return true
    }

    /**
     * [connection]'s `welcome`: taken only while [connection] is the live one (security N1). [ended] clears `live`
     * under the same lock, so a `welcome` that loses to its connection's end reaches neither [states] nor the owner.
     */
    internal fun welcomed(
        connection: LinkConnection,
        welcome: WelcomeBody,
    ) {
        synchronized(this) {
            if (live !== connection) return
            log.line("link: welcome")
            states.onConnected()
            setup.events.welcomed(welcome)
        }
    }

    internal fun deliver(frame: Envelope): Boolean = inbox.trySend(frame).isSuccess

    /** [connection]'s reply-channel frame: taken only while [connection] is the live one (as [welcomed]). */
    internal fun replyChannel(
        connection: LinkConnection,
        frame: Envelope,
    ) {
        synchronized(this) { if (live === connection) setup.events.replyChannel(frame) }
    }

    internal fun schedule(
        delay: Duration,
        task: () -> Unit,
    ): Future<*> = timer.schedule(io.timed(Runnable { task() }), delay.toMillis(), TimeUnit.MILLISECONDS)

    /** [connection]'s one terminal event: [states] takes it before the connection stops counting as live. */
    internal fun ended(
        connection: LinkConnection,
        event: LinkEvent,
    ) {
        val decision =
            synchronized(this) {
                states.on(event).also {
                    if (live === connection) {
                        live = null
                        setup.events.liveEnded()
                    }
                }
            }
        setup.events.decided(decision, event)
    }

    private companion object {
        const val INBOX_CAPACITY = 512
    }
}

private const val DEFAULT_ACK_DELAY_MS = 200L
private const val DEFAULT_WELCOME_TIMEOUT_S = 10L
