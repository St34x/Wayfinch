// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.audio.Lc3LibDecoder
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ConversationController
import app.hudcompanion.conversation.ConversationEntry
import app.hudcompanion.conversation.ConversationEvents
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.conversation.ConversationStore
import app.hudcompanion.conversation.ConversationVoice
import app.hudcompanion.conversation.DictationWiring
import app.hudcompanion.conversation.MicLease
import app.hudcompanion.conversation.NativeAiEnv
import app.hudcompanion.conversation.NativeAiTiming
import app.hudcompanion.conversation.PhoneDictation
import app.hudcompanion.conversation.UploadShare
import app.hudcompanion.conversation.VoiceChain
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.files.UploadSource
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.home.IdleScreen
import app.hudcompanion.service.LinkBattery
import app.hudcompanion.service.LinkChange
import app.hudcompanion.service.LinkSession
import app.hudcompanion.service.VoiceLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The dispatcher of the main looper (all glasses calls) and the one for blocking work (`HermesLink.start`). */
internal class ProtoDispatchers(
    val main: CoroutineDispatcher,
    val worker: CoroutineDispatcher,
)

/** T1.345: the glasses' connected state also reaches the link notification (its levels come with T1.357). */
private const val NANOS_PER_MS = 1_000_000L

private fun reportGlasses(state: GlassesTextState) =
    LinkBattery.report(LinkBattery.reading.copy(connected = state == GlassesTextState.CONNECTED))

/**
 * What the screen shows. The conversation fields ([link], [held], [sentId], [entries], [refusal], [revoked]) are the
 * main source set's [ConversationState] (T1.384a: every entry, no count limit, memory only, cleared on `Revoked`).
 * [glassesForgotten] (T1.372): "Forget glasses" took; the screen then says no glasses are saved, until the next
 * Connect.
 */
internal data class ProtoUi(
    val available: Boolean = true,
    val link: LinkStatus = LinkStatus(),
    val glasses: GlassesTextState = GlassesTextState.DISCONNECTED,
    val held: String? = null,
    val sentId: String? = null,
    val entries: List<ConversationEntry> = emptyList(),
    val refusal: String? = null,
    val revoked: Boolean = false,
    val forgetFailed: Boolean = false,
    val glassesForgotten: Boolean = false,
    val uploads: Map<String, UploadShare> = emptyMap(),
) {
    fun conversation() = ConversationState(link, held, sentId, entries, refusal, revoked, uploads)

    fun withConversation(c: ConversationState) =
        copy(
            link = c.link,
            held = c.held,
            sentId = c.sentId,
            entries = c.entries,
            refusal = c.refusal,
            revoked = c.revoked,
            uploads = c.uploads,
        )
}

/**
 * The debug-side owner of the link for the process (T1.245): the conversation itself (the one collector of `messages`
 * and `refusals`, the list, the send) is the main source set's [ConversationController] (T1.384a); this class adds the
 * session (open, close, restart, retry) and the glasses, from its own long-lived scope on the main dispatcher; the
 * activity only observes [ui], so a recreated screen reads the same state. Every glasses call is posted to that
 * scope, so it runs on the main looper whoever calls.
 *
 * This screen's `msg.in` names no lane (the server's home lane; a chosen agent's lane goes through the conversation's
 * send with a chat view) and every `msg.out` is an answer. T1.343: the controller is the session of `LinkService`,
 * which keeps the process in the
 * foreground-service state while the link is wanted; the service opens it and `Stop` closes it. After a revocation
 * whose flag write failed, the retry of that flag happens at the next `start()` (the link owner's rule).
 */
@Suppress("TooManyFunctions") // reason: T1.374 / T1.376b add the retry and Try again ports; the Home rework splits it
internal class ProtoController(
    private val linkOf: () -> ProtoLink?,
    val glasses: ProtoGlasses,
    private val dispatchers: ProtoDispatchers,
    available: Boolean = true,
) : LinkSession {
    /** A controller over a link the caller already has (the screen tests). */
    constructor(link: ProtoLink, glasses: ProtoGlasses, dispatchers: ProtoDispatchers, available: Boolean = true) :
        this({ link }, glasses, dispatchers, available)

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)

    /** Held across the whole worker body of [open], so two starts never overlap on the pooled worker. */
    private val serial = Mutex()
    private val shown = MutableStateFlow(ProtoUi(available = available))
    private var started = false
    private var asking = false
    private var begun = false
    private var wanted = false

    /** What `LinkService` hears when the session cannot run or the link was revoked. */
    @Volatile
    private var onEnd: () -> Unit = {}

    /** T1.377b: what `LinkService` hears when the server link comes up or drops (its ring line). */
    @Volatile
    private var serviceLink: (LinkChange) -> Unit = {}

    /** The one link listener: a drop first stops the followed dictation (its words stay), then the service hears it. */
    private val onLink: (LinkChange) -> Unit
        get() = { change ->
            if (!change.up) dictating?.linkLost()
            serviceLink(change)
        }

    @Volatile
    private var wasRefused = false

    @Volatile
    private var link: ProtoLink? = null

    /** The link whose `start()` returned with no `Stop` since (guarded by `this`); `close` stops only this one. */
    private var live: ProtoLink? = null

    /** The conversation lives inside [shown], so one atomic update covers the link, the list and the glasses. */
    private val store =
        object : ConversationStore {
            override val value: ConversationState get() = shown.value.conversation()

            override fun update(change: (ConversationState) -> ConversationState) =
                shown.update { it.withConversation(change(it.conversation())) }
        }

    /** T1.461: the native AI window's timings from the settings (set by [ProtoProcess]; defaults until then). */
    @Volatile
    var voiceTimings: () -> NativeAiTiming = { NativeAiTiming() }

    /**
     * `glasses.reply_page` from the settings (set by [ProtoProcess]; off until then): a reply that is not the open
     * voice turn's own is also drawn on our full-screen text page ([ConversationVoice.replyPage]).
     */
    @Volatile
    var replyPage: () -> Boolean = { false }

    private val voiceEnv = NativeAiEnv({ System.nanoTime() / NANOS_PER_MS }, VoiceLog::line) { voiceTimings() }

    /** The one voice lease: the glasses turn and the phone dictation both take it, whoever came first keeps it. */
    val voiceMic: MicLease get() = voiceEnv.mic

    /**
     * The composer mic's dictation the shell bound ([follow], cleared by [unfollow]); the link drop and the revocation
     * below stop it.
     */
    @Volatile
    private var dictating: PhoneDictation? = null

    /**
     * T1.452: "Hey Even" through our app: [ProtoProcess] hands each new glasses adapter's native AI window to it.
     * T1.453: each turn gets a fresh LC3 decoder over the prebuilt library spike S42 used (layout V1); when the
     * library does not load on this device the turn shows the speech error screen instead of guessing at the audio.
     */
    val voice =
        VoiceChain(scope, voiceEnv, { synchronized(this) { live }?.voiceServer() }, { Lc3LibDecoder.openOrNull() })

    private val conversation =
        ConversationController(
            store,
            scope,
            IdleScreen.events(
                object : ConversationEvents { // T1.451: the idle screen hears each event first
                    override fun answered(text: String) = glasses.show(text)

                    override fun revoked() {
                        dictating?.revoked() // the stream, its key and the recorder go in this run
                        glasses.clear()
                        glasses.dropPages() // T1.263 S-1: no old answer for Home, also with the glasses away
                        onEnd()
                    }

                    override fun linkChanged(change: LinkChange) = onLink(change)
                },
            ),
            ConversationVoice(voiceEnv.mic, { replyPage() }) { voice.agent.offer(it, voice.listening) }, // by corr
        )

    val ui: StateFlow<ProtoUi> = shown

    /** T1.371: the link reached `REVOKED` (the identity is wiped); a new link after a new enrolment resets it. */
    override val revoked: Boolean get() = conversation.revoked

    override fun watchLink(changed: (LinkChange) -> Unit) {
        serviceLink = changed
    }

    /**
     * The running link's dictation over [voiceEnv], so it shares the glasses turn's lease; null while no link runs.
     * Its keys go over the link running at each request ([liveHermes]), so a re-enrolment swap ([restart]) needs no
     * new binding.
     */
    override fun dictation(store: SettingsStore): DictationWiring? =
        liveHermes()?.let { DictationWiring(::liveHermes, store, voiceEnv) }

    private fun liveHermes() = synchronized(this) { live }?.hermes()

    override fun follow(phone: PhoneDictation): PhoneDictation = phone.also { dictating = it }

    override fun unfollow(phone: PhoneDictation) {
        synchronized(this) { if (dictating === phone) dictating = null }
    }

    /**
     * T1.343: `LinkService` opens the session (the screen only asks the service to start). Asks for the link on the
     * worker (T1.339: [linkOf] reads the stores and the Keystore, never on the main thread), then starts the
     * collectors (once per link) and the link. While there is no link the screen says it is not available and
     * [ended] runs; the next call asks once more; there is no retry loop. Once started, a call does nothing.
     */
    override fun open(ended: () -> Unit) {
        val first: Boolean
        synchronized(this) {
            onEnd = ended
            wanted = true
            if (started || asking) return
            asking = true
            first = !begun
            begun = true
        }
        if (first) {
            scope.launch {
                glasses.state.collect { s ->
                    shown.update { it.copy(glasses = s) }.also { reportGlasses(s) }
                }
            }
        }
        // one worker body at a time (the worker is a pool): a superseded start stops itself before the next one starts
        scope.launch(dispatchers.worker) {
            serial.withLock {
                val bound = runCatching { linkOf() }.getOrNull()
                val run =
                    synchronized(this@ProtoController) {
                        asking = false
                        started = bound != null && wanted // a Stop while the owner was asked: nothing starts
                        if (started) link = bound
                        started
                    }
                if (bound == null) {
                    wasRefused = true
                    shown.update { it.copy(available = false) }
                    onEnd()
                } else if (run) {
                    startLink(bound)
                }
            }
        }
    }

    /** On the worker, after the lookup: collects the link's flows once per link and starts it. */
    private fun startLink(bound: ProtoLink) {
        if (wasRefused) shown.update { it.copy(available = true) }
        conversation.attach(bound)
        bound.start()
        // R2-1: a Stop after `started = true` but before this start found no running link to stop: stop it here.
        // R1-9: the glasses come back too (also after a sticky restart); queued under the lock, so a Stop's release
        // is queued after it or finds `started` false and queues no resume.
        val kept =
            synchronized(this) {
                (started && link === bound).also {
                    if (it) live = bound
                    if (it) scope.launch { glasses.resume() }
                }
            }
        if (!kept) bound.stop()
    }

    /**
     * T1.343 `Stop`: stops the link (also while [open] still asks the owner or the link is starting: the start then
     * stops it itself) and releases the glasses adapter. The last of `open` and `close` wins.
     */
    override fun close() {
        val bound =
            synchronized(this) {
                wanted = false
                if (!started) return
                started = false
                live.also { live = null }
            }
        bound?.stop()
        scope.launch { glasses.release() }
    }

    /**
     * SEC-SPEC-02: a re-enrolment swap stopped and dropped the link of the old key (`LinkEntry.onSwapped`). A started
     * session forgets it and asks the owner again, which builds the link of the new key; the glasses stay. Not started:
     * nothing (the next [open] asks anyway).
     */
    fun restart() {
        val ended =
            synchronized(this) {
                if (!started) return
                started = false
                live = null
                onEnd
            }
        open(ended)
    }

    /**
     * T1.374 R1-4, from `LinkService`'s worker: a returned network asks the started link for one attempt now. Nothing
     * while no link runs or while the link is connected (review T1.375 I2). Since T1.411 `retryNow()` itself refuses a
     * live or opening connection and reads no store then, so this guard is redundant (review T1.411 I-5), kept as is.
     */
    override fun retryNow() {
        val bound = synchronized(this) { live } ?: return
        if (!bound.state.value.connected) bound.retryNow()
    }

    /**
     * T1.376b (R3-5): Home's "Try again", on the caller's thread (a worker: the link reads its stores). The
     * started link's `tryAgain()` in `REENROL` (one attempt per tap), else its `retryNow()` (T1.411: never while a
     * connection is live, in `UPDATE_APP` / `REVOKED`, or within its floor). It never asks the owner ([linkOf]) and
     * never starts or stops anything, so the tap itself reads and writes no store (SEC-SPEC-18). Nothing while no
     * link runs or while it is connected. True when the link made an attempt.
     */
    fun tryAgainNow(): Boolean {
        val bound = synchronized(this) { live } ?: return false
        val now = bound.state.value
        return when {
            now.connected -> false
            now.state == LinkState.REENROL -> bound.tryAgain()
            else -> bound.retryNow()
        }
    }

    fun canSend(text: String): Boolean = shown.value.let { it.conversation().canSend(text, it.available) }

    /** One typed `msg.in`, only while the link is up; false: nothing was sent and nothing is queued. */
    fun send(text: String): Boolean = conversation.send(text, shown.value.available, link)

    /** One typed `msg.in` to the agent of the chat view [to] (the Assistant tab's chip); false: nothing left. */
    fun send(
        text: String,
        to: ChatFilter,
    ): Boolean = conversation.send(text, shown.value.available, link, to)

    /** His message [text] with [files] to the agent of the view [to]: listed, uploaded, then one `msg.in`. */
    fun sendFiles(
        text: String,
        files: List<UploadSource>,
        to: ChatFilter,
    ): Boolean = conversation.sendFiles(text, files, shown.value.available, link, to)

    /** Retry of his not-sent message [id] with files (the missing files, then one `msg.in`). */
    fun retryFiles(id: String): Boolean = conversation.retryFiles(id, link)

    fun connectGlasses() {
        shown.update { it.copy(glassesForgotten = false) }
        scope.launch { glasses.connect() }
    }

    fun cancelGlasses() {
        scope.launch { glasses.cancel() }
    }

    fun forgetGlasses() {
        scope.launch {
            val done = glasses.forget()
            shown.update { it.copy(forgetFailed = !done, glassesForgotten = done) }
        }
    }
}
