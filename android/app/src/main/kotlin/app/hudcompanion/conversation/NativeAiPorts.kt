// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.settings.FollowUpRearm
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.gate.NativeAiPrompt
import kotlinx.coroutines.flow.Flow

/** Who holds the glasses microphone. There is one holder at a time (T1.430b): the owner of a talk takes it first. */
internal enum class MicOwner { NATIVE_AI, OWN_TALK }

/** The one-holder lease of the glasses microphone; touched on the main thread only. */
internal class MicLease {
    var holder: MicOwner? = null
        private set

    /** True when [owner] holds the mic now (it already did, or nobody did). */
    fun acquire(owner: MicOwner): Boolean {
        if (holder != null && holder != owner) return false
        holder = owner
        return true
    }

    fun release(owner: MicOwner) {
        if (holder == owner) holder = null
    }
}

/** The glasses side: one `0x07` payload per call; false = it did not leave (the link is gone). */
internal fun interface NativeAiGlasses {
    fun send(frame: ByteArray): Boolean

    /** The window opened or ended: the driver's 0xE0:12 window heartbeat follows it (T1.461). Default: nothing. */
    fun window(open: Boolean) = Unit
}

/** LC3 packets of the glasses mic. Collecting the flow arms the stream, cancelling it stops it. */
internal fun interface NativeAiAudio {
    fun packets(): Flow<ByteArray>
}

/**
 * What a speech-to-text stream says: the recognised words so far (replaced each time) or the end of an utterance.
 * [Words.settled] is the part of [Words.text] the provider already made final (same form: the window's text of final
 * tokens only); a source that cannot tell gives the whole text.
 */
internal sealed interface SttEvent {
    data class Words(
        val text: String,
        val settled: String = text,
    ) : SttEvent

    data object EndOfUtterance : SttEvent
}

/** The speech provider (Soniox sits behind it): audio in, [SttEvent]s out; a failure is a [NativeAiException]. */
internal fun interface NativeAiSpeech {
    fun transcribe(audio: Flow<ByteArray>): Flow<SttEvent>
}

/** Hermes: the recognised words in, the answer out; a failure is a [NativeAiException]. */
internal fun interface NativeAiAgent {
    suspend fun answer(question: String): String
}

/** Which error screen of the window a failure shows: NETWORK 1, SERVER 3, SPEECH 7, AGENT 8. */
internal enum class NativeAiFailure(
    val prompt: NativeAiPrompt,
) {
    NETWORK(NativeAiPrompt.NETWORK_ERR),
    SERVER(NativeAiPrompt.SERVER_ERR),
    SPEECH(NativeAiPrompt.ASR_SERVER_ERR),
    AGENT(NativeAiPrompt.AI_SERVER_ERR),
}

/** A port failed. No message on purpose: nothing of the spoken text or the answer rides on it. */
internal class NativeAiException(
    val failure: NativeAiFailure,
) : Exception(failure.name)

/** The four things the session talks to. */
internal class NativeAiPorts(
    val glasses: NativeAiGlasses,
    val audio: NativeAiAudio,
    val speech: NativeAiSpeech,
    val agent: NativeAiAgent,
)

/**
 * Clock in ms, trace sink (ids, sizes and counters only, never a word), the mic lease and the timings as the settings
 * say now ([timings]; a session reads them once per window, at the wake).
 */
internal class NativeAiEnv(
    val clock: () -> Long,
    val trace: (String) -> Unit = {},
    val mic: MicLease = MicLease(),
    private val timings: () -> NativeAiTiming = { NativeAiTiming() },
) {
    val timing: NativeAiTiming get() = timings()
}

/**
 * The timings and switches of a session (R16: each one a setting or a constant named here). There is no length limit
 * on what he says: [noSpeechMs] counts from the last words, so the first turn goes on as long as words keep arriving;
 * [silencePauseMs] is the pause after the end of an utterance. His words go to the window live, at most every
 * [askGapMs]; while the agent works ANALYSE is repeated every [analyseRepeatMs]. After an answer, with
 * [continueAfterReply] (setting `voice.continue_after_reply`, ON) the window stays open and the next utterance is the
 * next turn; the mic listens for it [followUpSilenceMs] (setting `voice.follow_up_silence_s`, 20 s; 0 = Never, no
 * timeout), then the speech stream stops and the answer stays on the window (no EXIT). Only a real phrase starts his
 * words or extends a wait ([NativeAiPhrase]: a final token, or [phraseMinWords] words, or [phraseMinChars]
 * letters/digits; settings `voice.phrase_min_words` 2, `voice.phrase_min_chars` 2). While the speech gate holds audio
 * back, a provider keepalive goes every [sttKeepaliveMs] (setting `voice.stt_keepalive_ms`, 10 s). [followUpRearm]
 * (setting `voice.follow_up_rearm`) says when the window goes back to listening (ENTER): [rearmDelayMs] (setting
 * `voice.follow_up_rearm_delay_ms`, 0) after the glasses' STREAM_COMPLETE, or [rearmFallbackMs] after the answer's end
 * frame when STREAM_COMPLETE never comes. With continue off, the answer stays up [replyHoldMs] (setting
 * `voice.reply_hold_s`, 8 s) and the phone sends EXIT. [windowPageBeat]
 * (setting `link.native_ai_page_beat`, ON) runs the 0xE0:12 heartbeat while the window is open.
 */
internal data class NativeAiTiming(
    val heartbeatMs: Long = 2_000,
    val noSpeechMs: Long = 15_000,
    val silencePauseMs: Long = 800,
    val chunkGapMs: Long = 150,
    val askGapMs: Long = 500,
    val analyseRepeatMs: Long = 2_000,
    val replyHoldMs: Long = 8_000,
    val followUpSilenceMs: Long = 20_000,
    val continueAfterReply: Boolean = true,
    val windowPageBeat: Boolean = true,
    val followUpRearm: FollowUpRearm = FollowUpRearm.AFTER_COMPLETE,
    val rearmDelayMs: Long = 0,
    val rearmFallbackMs: Long = 4_000,
    val phraseMinWords: Int = 2,
    val phraseMinChars: Int = 2,
    val sttKeepaliveMs: Long = 10_000,
)

private const val MS_PER_S = 1_000L

/** The timings of the native AI window from the settings (`voice.*`, `link.native_ai_page_beat`); the rest default. */
internal fun nativeAiTiming(store: SettingsStore): NativeAiTiming =
    NativeAiTiming(
        replyHoldMs = store.get(SettingKeys.VOICE_REPLY_HOLD_S) * MS_PER_S,
        followUpSilenceMs = store.get(SettingKeys.VOICE_FOLLOW_UP_SILENCE_S) * MS_PER_S,
        continueAfterReply = store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY),
        windowPageBeat = store.get(SettingKeys.LINK_NATIVE_AI_PAGE_BEAT),
        followUpRearm = store.get(SettingKeys.VOICE_FOLLOW_UP_REARM),
        rearmDelayMs = store.get(SettingKeys.VOICE_FOLLOW_UP_REARM_DELAY_MS).toLong(),
        phraseMinWords = store.get(SettingKeys.VOICE_PHRASE_MIN_WORDS),
        phraseMinChars = store.get(SettingKeys.VOICE_PHRASE_MIN_CHARS),
        sttKeepaliveMs = store.get(SettingKeys.VOICE_STT_KEEPALIVE_MS).toLong(),
    )

/** Where a session is; [IDLE] is the only phase that is not [NativeAiSession.busy]. */
internal enum class NativeAiPhase { IDLE, LISTENING, THINKING, ANSWERING, HOLDING }

/** Why a session ended: it goes into one trace line. [HOLD_DONE]: the hold after an answer or an error ran out. */
internal enum class NativeAiEnd { NO_SPEECH, DOUBLE_TAP, LINK_LOST, GLASSES_EXIT, STOPPED, HOLD_DONE }
