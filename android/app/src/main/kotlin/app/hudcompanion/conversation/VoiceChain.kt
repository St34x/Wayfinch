// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.audio.Lc3Decoder
import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.stt.SonioxProtocol
import app.hudcompanion.glasses.port.NativeAiLink
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.SpeechSocket
import app.hudcompanion.hermeslink.link.SpeechSocketListener
import app.hudcompanion.hermeslink.link.SpeechSockets
import app.hudcompanion.hermeslink.link.VOICE_GRANT_TIMEOUT
import app.hudcompanion.hermeslink.link.VoiceGrantResult
import app.hudcompanion.hermeslink.link.sendSpoken
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.protocol.generated.MsgInStt
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.VoiceSessionOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.time.Duration

/**
 * Where the conversation puts one `msg.out` (T1.455): [TURN] the open spoken turn took it (the window shows it),
 * [LATE] a spoken answer that is not the open turn's (the phone list only, nothing on the glasses, B-65), [NONE] a
 * typed conversation's answer (the list and the glasses, as before).
 */
internal enum class SpokenRoute { TURN, LATE, NONE }

/** The server side of a spoken turn: keys and the spoken `msg.in` (its id, null = not sent). */
internal interface VoiceServer {
    suspend fun key(renewal: Boolean): SpeechKey?

    /** How a key request that timed out or found no link is tried again (G3); a server without retries ignores it. */
    fun retryWith(policy: () -> KeyRetryPolicy) = Unit

    fun sendSpoken(
        text: String,
        sessionId: String,
        audioMs: Long,
    ): String?
}

/**
 * The agent port of the native AI session (T1.452, T1.455): the words go out as a spoken `msg.in`, and the answer is
 * every `msg.out` whose `corr` is that `msg.in`'s id, joined in order, up to the one marked `final` (the server splits
 * a long answer into parts, with no length cap). A `msg.out` for any other id (or none) is not this turn's: it goes to
 * the phone list only ([SpokenRoute.LATE], B-65) with one trace line of ids and sizes. [offer] is fed by the one
 * collector of the link's replies ([ConversationController]) while the native AI session holds the mic. No time
 * limit: the window's own exit, a double tap or a lost link ends the wait. The question itself (the filtered words
 * that went out, origin voice) is listed in the chat log through [chat] when its `msg.in` is sent.
 */
internal class VoiceAgent(
    private val server: () -> VoiceServer?,
    private val turn: () -> Pair<String, Long>?,
    private val trace: (String) -> Unit = {},
    private val chat: () -> ChatLog? = { null },
) : NativeAiAgent {
    private val parts = Channel<MsgOutBody>(Channel.UNLIMITED)

    /** The `msg.in` id of the turn waiting for its answer, and the last spoken id asked; main thread only. */
    private var open: String? = null
    private var asked: String? = null

    /**
     * Where one `msg.out` goes ([listening]: the native AI session holds the mic). [SpokenRoute.TURN] only for the
     * open turn's `corr`; another id while the window is up, or the answer of an earlier spoken turn, is
     * [SpokenRoute.LATE] (the phone list only, nothing on the glasses, B-65); anything else is [SpokenRoute.NONE].
     */
    fun offer(
        reply: LinkReply,
        listening: Boolean,
    ): SpokenRoute {
        val corr = reply.corr
        val id = open
        return when {
            listening && id != null && corr == id -> {
                if (parts.trySend(reply.body).isSuccess) SpokenRoute.TURN else SpokenRoute.LATE
            }

            !listening && (corr == null || corr != asked) -> {
                SpokenRoute.NONE
            }

            else -> {
                SpokenRoute.LATE.also { traceLate(reply, id) }
            }
        }
    }

    /** One line for an answer that is not the open turn's: ids, size and the final flag, never the text. */
    private fun traceLate(
        reply: LinkReply,
        id: String?,
    ) {
        val text = reply.body.text
        trace("voice: late answer corr=${reply.corr} open=$id bytes=${text.encodeToByteArray().size}")
    }

    /**
     * His spoken [question] (the filtered words that went out as the `msg.in`, [sent] its id or null = not sent) into
     * the chat log like a typed one: origin voice, the lane the voice setting names (null: the home
     * lane, filed under its answer's lane). Through [ChatLog.asked], so a send that did not go out is listed the way a
     * typed one is (no link: nothing). One line with the id, never the text. Best effort: the chat is a side effect
     * of the turn, so a failure of the lookup or the store (any exception but a cancellation) is traced as one line
     * with the exception's class only and never fails the turn (APK 6025: a lookup that refused the main thread
     * ended every voice question in the AI server error screen).
     */
    @Suppress("TooGenericExceptionCaught", "UnreachableCatchBlock") // the chat record never fails a spoken turn
    private fun record(
        question: String,
        sent: String?,
    ) {
        try {
            val log = chat() ?: return
            val result = sent?.let { LinkSend.Sent(it) } ?: LinkSend.NotConnected
            val listed = log.asked(question, log.voiceAddressee(), ChatOrigin.VOICE, result) ?: return
            trace("chat: recorded origin=voice id=${listed.id}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace("chat: record_failed type=${e::class.simpleName}")
        }
    }

    override suspend fun answer(question: String): String {
        while (parts.tryReceive().isSuccess) Unit // an answer of an earlier turn is not this one's
        val (sessionId, audioMs) = turn() ?: throw NativeAiException(NativeAiFailure.SPEECH)
        val link = server() ?: throw NativeAiException(NativeAiFailure.NETWORK)
        val sent = link.sendSpoken(question, sessionId, audioMs)
        if (sent == null) {
            record(question, null)
            throw NativeAiException(NativeAiFailure.NETWORK)
        }
        // before the chat record: the answer of a question that is out is this turn's, whatever the record does
        open = sent
        asked = sent
        trace("voice: asked bytes=${question.encodeToByteArray().size} id=$sent")
        val answer = StringBuilder()
        var count = 0
        try {
            record(question, sent)
            do {
                val part = parts.receive()
                answer.append(part.text)
                count++
            } while (!part.final)
        } finally {
            open = null
        }
        trace("voice: answer parts=$count bytes=${answer.toString().encodeToByteArray().size}")
        return answer.toString()
    }
}

/**
 * [VoiceServer] over the real link: `voice.session` grants (renewal = followUp) and `sendSpoken` (origin wake). A grant
 * that is not given goes to [trace] as one line with its kind and the server's refusal code only (never a token). Each
 * request waits [keyWait] (the setting `voice.key_wait_ms`, read per request) for its key. The lane's own lines (key
 * granted, refused, timed out, a late key dropped) go to [trace] too, so the log export carries them (T1.460).
 */
internal class HermesVoiceServer(
    private val link: HermesLink,
    private val trace: (String) -> Unit = {},
    private val keyWait: () -> Duration = { VOICE_GRANT_TIMEOUT },
    private val origin: VoiceSessionOrigin = VoiceSessionOrigin.WAKE,
) : VoiceServer {
    init {
        link.voice.mirror(SessionLog(trace))
    }

    private var retry: () -> KeyRetryPolicy = { KeyRetryPolicy() }

    override fun retryWith(policy: () -> KeyRetryPolicy) {
        retry = policy
    }

    override suspend fun key(renewal: Boolean): SpeechKey? {
        val result =
            requestWithRetry(retry(), trace) { link.voice.requestGrant(origin, followUp = renewal, wait = keyWait()) }
        val granted = result as? VoiceGrantResult.Granted
        if (granted == null) trace("voice: key_refused renewal=$renewal code=${refusalCode(result)}")
        val grant = granted?.grant ?: return null
        return grant.takeToken()?.let { token ->
            SpeechKey(grant.sessionId, grant.endpoint, token, grant.sessionCapS * MS, grant.config.model)
        }
    }

    /** The refusal reason the server sent, or the kind of a grant that never came. */
    private fun refusalCode(result: VoiceGrantResult): String =
        when (result) {
            is VoiceGrantResult.Refused -> result.reason.name.lowercase()
            VoiceGrantResult.Timeout -> "timeout"
            VoiceGrantResult.Offline -> "offline"
            VoiceGrantResult.Revoked -> "revoked"
            is VoiceGrantResult.Granted -> "granted"
        }

    override fun sendSpoken(
        text: String,
        sessionId: String,
        audioMs: Long,
    ): String? {
        // the schema bounds stt.audioMs (0-60000, an audit-only claim the server never trusts): a longer turn reports
        // the bound, never a refused msg.in
        val claimed = audioMs.coerceIn(0L, STT_AUDIO_MS_MAX)
        return link.sendSpoken(text, VoiceSessionOrigin.WAKE, MsgInStt(sessionId, PROVIDER, claimed))
    }

    private companion object {
        const val MS = 1_000L
        const val PROVIDER = "soniox" // the schema's only provider const
        const val STT_AUDIO_MS_MAX = 60_000L
    }
}

/** [SpeechStreams] over [SpeechSockets]: one provider WebSocket per key. */
internal class SocketSpeechStreams(
    private val sockets: SpeechSockets = SpeechSockets(),
    pingMs: () -> Long = { 0 },
) : SpeechStreams {
    init {
        sockets.pingMs = pingMs // the interval is read at each open: the setting may change between windows
    }

    override fun open(
        key: SpeechKey,
        start: String,
        events: SpeechStreamEvents,
    ): SpeechStream? {
        val listener =
            object : SpeechSocketListener {
                override fun frame(text: String) = events.frame(text)

                override fun closed(code: Int) = events.closed(code)
            }
        val socket: SpeechSocket = sockets.open(key.endpoint, key.token, start, listener) ?: return null
        return object : SpeechStream {
            override fun audio(pcm: ByteArray): Boolean = socket.audio(pcm)

            override fun finish() {
                socket.finish()
            }

            override fun cancel() = socket.cancel()

            override fun keepalive(): Boolean = socket.text(SonioxProtocol.keepaliveMessage())

            override fun ping(id: Int): Boolean = socket.text(SonioxProtocol.pingMessage(id))
        }
    }
}

/**
 * "Hey Even" through our app (T1.452): binds one glasses adapter's native AI window to a [NativeAiSession] whose
 * ports are the real ones: the glasses' `0x07` send and mic, [RenewingSpeech] over the server's keys and the provider
 * socket, and [VoiceAgent]. Every inbound `0x07` event is traced by its kind only, then handed to the session, which
 * answers WAKE_UP with ENTER at once on the main thread.
 */
internal class VoiceChain(
    private val scope: CoroutineScope,
    private val env: NativeAiEnv,
    private val server: () -> VoiceServer?,
    private val decoder: () -> Lc3Decoder?,
) {
    private var turn: Pair<String, Long>? = null
    private var bound: Job? = null
    private var session: NativeAiSession? = null
    private var attached = 0
    val agent = VoiceAgent(server, { turn }, env.trace) { chat() }

    /** The process's one chat log (the debug wiring sets it, the log the link's `chat` is): spoken questions go in. */
    var chat: () -> ChatLog? = { null }

    /** The filler filter of the next speech stream (the settings decide, never the app's UI language). */
    var fillers: () -> FillerFilter? = { null }

    /** The noise gate of the next window's speech stream (VOICE-VAD-SILERO: the settings pick Silero or none). */
    var gate: () -> SpeechGate = { passThroughGate }

    /** True while the native AI session holds the mic: the link's answers then belong to [agent]. */
    val listening: Boolean get() = env.mic.holder == MicOwner.NATIVE_AI

    fun attach(glasses: NativeAiLink) {
        bound?.cancel()
        session?.stop()
        env.trace("voice: attached n=${++attached}")
        val keys =
            SpeechKeys { renewal ->
                val started = env.clock()
                env.trace("voice: key_request renewal=$renewal")
                server()?.also { it.retryWith { env.timing.keyRetry() } }?.key(renewal).also { k ->
                    if (k != null && !renewal) turn = k.sessionId to 0L
                    env.trace("voice: key renewal=$renewal ok=${k != null} ms=${env.clock() - started}")
                }
            }
        // a refused endpoint leaves a trace line; the socket pings at the setting's interval
        val streams = SocketSpeechStreams(SpeechSockets(trace = env.trace)) { env.timing.sttPingMs }
        val speech =
            RenewingSpeech(
                SpeechPorts(keys, streams, decoder, env).also {
                    it.fillers = { fillers() }
                    it.gate = { gate() }
                },
            )
        val window =
            object : NativeAiGlasses {
                override fun send(frame: ByteArray): Boolean = glasses.send(frame)

                override fun window(open: Boolean) = glasses.window(open)
            }
        val ports = NativeAiPorts(window, { glasses.micPackets() }, speech, agent)
        val made = NativeAiSession(ports, env, scope).also { session = it }
        var wokeAt = 0L
        bound =
            scope.launch {
                glasses.events.collect { event ->
                    val now = env.clock()
                    if (event is app.hudcompanion.glasses.gate.NativeAiEvent.WakeUp) wokeAt = now
                    env.trace("voice: event ${event::class.simpleName} sinceWakeMs=${now - wokeAt}")
                    made.onEvent(event)
                    turn = turn?.let { it.first to (now - wokeAt) }
                }
            }
    }

    fun stop() {
        bound?.cancel()
        session?.stop()
    }
}
