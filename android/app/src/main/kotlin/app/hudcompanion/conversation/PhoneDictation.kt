// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.weather.AskPort
import app.hudcompanion.weather.AskStep
import app.hudcompanion.weather.WeatherAsk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The phone microphone of a dictation: collecting [packets] records PCM, [release] stops the recorder at once. */
internal interface DictationRecorder : NativeAiAudio {
    fun release()
}

/** The input field a dictation writes into: its text, the insertion point (null = no focus: the end), a replace. */
internal interface DictationField {
    val text: String
    val cursor: Int?

    fun replace(
        start: Int,
        end: Int,
        words: String,
    )
}

/**
 * What the look shows beside the mic (DICT-3's look): [BUSY] = his tap found the voice held by the glasses (one short
 * line), [HELD] = the glasses hold the voice and he has not tapped (the mic dims, no line), [REFUSED] = the speech
 * service answered the upgrade with an HTTP status 300-599 (one short line, the dictation ended).
 */
internal enum class DictationNotice { NONE, BUSY, DENIED, UNAVAILABLE, HELD, REFUSED }

/** Why a dictation stopped; one word of the `dictation: stop` line. */
internal enum class DictationStop { TAP, SEND, EDIT, BACKGROUND, LINK, STREAM, REVOKED, SILENCE }

/**
 * The ports of a dictation: the recorder, the speech provider (a [RenewingSpeech] over PCM frames), the permission
 * ask, the field, whether the composer can take it now ([ready]: a welcomed link and a writable lane) and the stop
 * after silence ([silenceMs], setting `voice.dictation_silence_s`; 0 = Never, the default).
 */
internal class DictationPorts(
    val recorder: DictationRecorder,
    val speech: NativeAiSpeech,
    val ask: AskPort,
    val field: DictationField,
) {
    var ready: () -> Boolean = { true }
    var silenceMs: () -> Long = { 0L }
}

/**
 * Voice into the Assistant input field from the phone microphone (operator D1 of 2026-11-21). Only his mic tap
 * ([tap]) starts it: permission (the one ask helper, [WeatherAsk.ask]) -> the voice lease ([MicOwner.PHONE_DICTATION];
 * a glasses turn that holds it wins, and [notice] follows the lease: the mic dims while the glasses hold the voice) ->
 * the recorder -> one `voice.session` (origin `ptt`) and the stream. The words go
 * live into the field at the insertion point of the tap; each new recognition replaces only the dictation's own span.
 * It never sends: Send stays his tap ([stopForSend] first). It stops on a second tap, his own edit ([edited]), leaving
 * the chat or the background ([background]), link loss ([linkLost]), revocation ([revoked]), a failed key or stream,
 * and after [DictationPorts.silenceMs] without a new word when he set one; never on a pause and with no length
 * limit. Trace lines carry counts and reasons only, never a word or a key. Main thread only.
 */
@Suppress("TooManyFunctions") // reason: one function per stop cause the shell and the link report, plus four steps
internal class PhoneDictation(
    private val ports: DictationPorts,
    private val env: NativeAiEnv,
    private val scope: CoroutineScope,
) {
    var listening = false
        private set
    var notice = DictationNotice.NONE
        private set

    /** Called after every change of [listening] or [notice] (the look redraws). */
    var onChange: () -> Unit = {}

    private var job: Job? = null
    private var asking = false
    private var start = 0
    private var length = 0
    private var writing = false
    private var words = 0
    private var lastWordAt = 0L

    init {
        env.mic.onHolder = ::holderChanged
        if (glassesHold()) notice = DictationNotice.HELD
    }

    /** His tap on the mic: start, or stop when it listens. */
    fun tap() {
        when {
            listening -> stop(DictationStop.TAP)
            !ports.ready() -> env.trace("dictation: refused reason=not_ready")
            ports.ask.granted() -> begin()
            else -> askFirst()
        }
    }

    /** Android's answer to the dialog of a [tap]: Allow starts the dictation from that same tap. */
    fun permission(granted: Boolean) {
        if (!asking) return
        asking = false
        if (granted && ports.ready()) begin()
    }

    /** The field changed: his edit while it listens is kept and stops the dictation; our own writes are ignored. */
    fun edited() {
        if (listening && !writing) stop(DictationStop.EDIT)
    }

    /** Send while it listens: the stream ends first, so the field holds exactly what goes and no later word lands. */
    fun stopForSend() = stop(DictationStop.SEND)

    /** The chat left the screen (another tab, the background, the screen off, a rebuild): released in this call. */
    fun background() = stop(DictationStop.BACKGROUND)

    fun linkLost() = stop(DictationStop.LINK)

    fun revoked() = stop(DictationStop.REVOKED)

    /** Another owner (the glasses turn) holds the voice now. */
    private fun glassesHold(): Boolean = env.mic.holder.let { it != null && it != MicOwner.PHONE_DICTATION }

    /**
     * The voice was taken or given back: while the glasses hold it the mic dims ([DictationNotice.HELD], or the line
     * of his tap, [DictationNotice.BUSY], stays); an earlier refused or failed line gives way to it (his next tap
     * decides the line again). When they give the voice back that state ends.
     */
    private fun holderChanged() {
        val held = glassesHold()
        val next =
            when {
                held && notice != DictationNotice.BUSY -> DictationNotice.HELD
                !held && (notice == DictationNotice.HELD || notice == DictationNotice.BUSY) -> DictationNotice.NONE
                else -> notice
            }
        if (next != notice) {
            notice = next
            onChange()
        }
    }

    private fun askFirst() {
        val step = WeatherAsk.ask(ports.ask, "dictation", env.trace)
        asking = step == AskStep.REQUEST
        notice = if (asking) DictationNotice.NONE else DictationNotice.DENIED
        onChange()
    }

    private fun begin() {
        ports.ask.asked = false // a later "Only this time" expiry asks again (Android's dialog, not the settings page)
        if (!env.mic.acquire(MicOwner.PHONE_DICTATION)) {
            env.trace("dictation: stop reason=busy streams=0 bytes=0")
            notice = DictationNotice.BUSY
            onChange()
            return
        }
        val field = ports.field
        start = (field.cursor ?: field.text.length).coerceIn(0, field.text.length)
        length = 0
        words = 0
        lastWordAt = env.clock()
        listening = true
        notice = DictationNotice.NONE
        env.trace("dictation: start")
        onChange()
        job = stream()
        val silence = ports.silenceMs()
        if (silence > 0) watchSilence(silence)
    }

    private fun stream(): Job =
        scope.launch {
            try {
                ports.speech.transcribe(ports.recorder.packets()).collect { event ->
                    if (event is SttEvent.Words) show(event.text)
                }
                // the recorder ended by itself (the platform took the mic): the words so far stay
                if (listening) stop(DictationStop.STREAM, DictationNotice.UNAVAILABLE)
            } catch (e: NativeAiException) {
                env.trace("dictation: failed failure=${e.failure.name.lowercase()}")
                val shown = if (e.httpStatus != null) DictationNotice.REFUSED else DictationNotice.UNAVAILABLE
                if (listening) stop(DictationStop.STREAM, shown)
            }
        }

    private fun watchSilence(silenceMs: Long) =
        scope.launch {
            while (listening) {
                val left = lastWordAt + silenceMs - env.clock()
                if (left <= 0) {
                    stop(DictationStop.SILENCE)
                    break
                }
                delay(left)
            }
        }

    /** The dictation's words so far replace its own span; text before and after it never changes. */
    private fun show(text: String) {
        if (!listening) return
        val field = ports.field
        val before = field.text.getOrNull(start - 1)
        val span = if (text.isNotBlank() && before != null && !before.isWhitespace()) " $text" else text
        writing = true
        try {
            field.replace(start, start + length, span)
        } finally {
            writing = false
        }
        length = span.length
        words++
        lastWordAt = env.clock()
    }

    private fun stop(
        reason: DictationStop,
        shown: DictationNotice = DictationNotice.NONE,
    ) {
        if (!listening) return
        listening = false
        ports.recorder.release()
        job?.cancel()
        job = null
        env.mic.release(MicOwner.PHONE_DICTATION)
        notice = shown
        env.trace("dictation: stop reason=${reason.name.lowercase()} updates=$words")
        onChange()
    }
}
