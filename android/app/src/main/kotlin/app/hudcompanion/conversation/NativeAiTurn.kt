// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How one turn ended: [GONE] = the session ended while it ran (link, double tap, EXIT); nothing is left to do. */
internal enum class NativeAiTurnResult { ANSWERED, FAILED, NO_SPEECH, GONE }

/**
 * What he said so far in one turn. The turn ends [NativeAiTiming.silencePauseMs] after an end of utterance that
 * follows words, or [guard] after the last words (or after the start, with no words): there is no limit on the
 * total length. A [guard] of 0 or less is Never (`voice.follow_up_silence_s` 0): no deadline until an end of
 * utterance. An end of utterance with no words before it, and blank words, are no speech.
 */
internal class NativeAiUtterance(
    private var lastWordsAt: Long,
    private val timing: NativeAiTiming,
    private val guard: Long = timing.noSpeechMs,
) {
    private var words = ""
    private var endedAt = NOT_ENDED

    /** The wait after the last words; Never makes `lastWordsAt + guardMs` exactly [NO_DEADLINE], with no overflow. */
    private val guardMs: Long get() = if (guard > 0) guard else NO_DEADLINE - lastWordsAt

    fun accept(
        event: SttEvent,
        now: Long,
    ) {
        when (event) {
            is SttEvent.Words -> {
                if (event.text.isNotBlank()) {
                    words = event.text
                    lastWordsAt = now
                    endedAt = NOT_ENDED
                }
            }

            SttEvent.EndOfUtterance -> {
                if (words.isNotBlank() && endedAt == NOT_ENDED) endedAt = now
            }
        }
    }

    /** The time (ms of the clock) at which the turn is over if nothing more arrives; [NO_DEADLINE] for Never. */
    fun deadline(): Long = if (endedAt != NOT_ENDED) endedAt + timing.silencePauseMs else lastWordsAt + guardMs

    /** The words, or null when nothing was said. */
    fun result(): String? = words.ifBlank { null }

    /** Why the deadline ended the capture: the pause after an end of utterance, or no (new) words in time. */
    fun endReason(): String =
        when {
            endedAt != NOT_ENDED -> "end_of_utterance"
            words.isBlank() -> "no_speech"
            else -> "no_new_words"
        }

    companion object {
        /** No deadline (Never): a sentinel, never a clock value plus a huge number. */
        const val NO_DEADLINE = Long.MAX_VALUE
        private const val NOT_ENDED = -1L
    }
}

/** What a turn talks through: the agent, the session's outbox, the env and the window's timings (read at the wake). */
internal class NativeAiTalk(
    val agent: NativeAiAgent,
    val out: NativeAiOutbox,
    val env: NativeAiEnv,
    val timing: NativeAiTiming,
)

/**
 * One turn of the native AI window (T1.461 flow of the survey's working references): his words go to the window live
 * as ASK while he speaks ([NativeAiLiveAsk]); at the end VAD_INFO (speech ended), then ANALYSE, repeated every
 * [NativeAiTiming.analyseRepeatMs] while the agent works; the answer as REPLY chunks plus the end frame. A failure of a
 * port (a refused key after the lane's whole wait, a speech or an agent error) shows its error screen; nothing else
 * does. [setPhase] tells the session where it is; [beforeWords] runs right before each text of his goes out (the
 * follow-up re-arm sends its ENTER there). The words come from the window's one speech stream.
 */
internal class NativeAiTurn(
    private val talk: NativeAiTalk,
    private val setPhase: (NativeAiPhase) -> Unit,
    private val beforeWords: () -> Unit = {},
) {
    private val env: NativeAiEnv get() = talk.env
    private val out: NativeAiOutbox get() = talk.out
    private val phrase = NativeAiPhrase(talk.timing.phraseMinWords, talk.timing.phraseMinChars)

    /** Texts of the stream that were no phrase (noise) and moved nothing, in this turn's capture. */
    private var ignored = 0

    /** The window's whole text up to the end of this turn: the next turn's words are what follows it. */
    var heard: String = ""
        private set

    /** Listens for [guardMs] at most with no words; the stream's texts after [before] are this turn's [words]. */
    @Suppress("TooGenericExceptionCaught") // a port failure ends the turn with an error screen, never the process
    suspend fun run(
        words: ReceiveChannel<SttEvent>,
        before: String,
        guardMs: Long,
    ): NativeAiTurnResult {
        heard = before
        var stage = NativeAiFailure.SPEECH
        return try {
            val said = listen(words, guardMs) ?: return NativeAiTurnResult.NO_SPEECH
            stage = NativeAiFailure.AGENT
            answer(said)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // a cancelled turn (session ended) rethrows here and shows nothing
            fail((e as? NativeAiException)?.failure ?: stage, e)
        }
    }

    @Suppress("RedundantSuspendModifier") // detekt misses the suspend call inside the withTimeoutOrNull block
    private suspend fun listen(
        words: ReceiveChannel<SttEvent>,
        guardMs: Long,
    ): String? {
        val started = env.clock()
        var before = heard
        var utterance = NativeAiUtterance(started, talk.timing, guardMs)
        val live = NativeAiLiveAsk(out, talk.timing.askGapMs, env.clock)
        while (true) {
            val wait = minOf(utterance.deadline(), live.dueAt()) - env.clock()
            val got = withTimeoutOrNull(maxOf(0L, wait)) { words.receiveCatching() }
            val closed = got?.isClosed == true
            if (closed || (got == null && env.clock() >= utterance.deadline())) {
                got?.exceptionOrNull()?.let { throw it }
                if (!droppedShort(utterance)) return captured(utterance, live, started)
                // the dropped text extends nothing: the guard counts from the turn's start again
                utterance = NativeAiUtterance(started, talk.timing, guardMs)
                before = heard
                if (closed) return captured(utterance, live, started)
                continue
            }
            hear(got?.getOrNull(), before, utterance, live)
            live.flush()
        }
    }

    /**
     * One event of the stream. His new words count only once they are a real phrase ([NativeAiPhrase.extends]); a
     * changed partial of noise before that moves no guard, sends no ASK and no re-arm ENTER (counted in [ignored]).
     */
    private fun hear(
        event: SttEvent?,
        before: String,
        utterance: NativeAiUtterance,
        live: NativeAiLiveAsk,
    ) {
        if (event !is SttEvent.Words) {
            event?.let { utterance.accept(it, env.clock()) }
            return
        }
        heard = event.text
        val new = wordsAfter(before, event.text)
        val settled = if (event.settled.length > before.length) wordsAfter(before, event.settled) else ""
        if (utterance.result() == null && new.isNotBlank() && !phrase.extends(new, settled)) {
            ignored++
            return
        }
        utterance.accept(SttEvent.Words(new), env.clock())
        val said = utterance.result()
        if (said != null) beforeWords()
        live.offer(said.orEmpty())
    }

    /** True when the capture's words are below the phrase minimum: dropped, not asked (one line of counts). */
    private fun droppedShort(utterance: NativeAiUtterance): Boolean {
        val said = utterance.result()
        val short = said != null && !phrase.enough(said)
        if (short) {
            val (words, chars) = phrase.counts(said.orEmpty())
            env.trace("nativeai: dropped short utterance words=$words chars=$chars")
        }
        return short
    }

    /** The capture ended (deadline or closed stream): the final words reach the window. */
    private suspend fun captured(
        utterance: NativeAiUtterance,
        live: NativeAiLiveAsk,
        started: Long,
    ): String? {
        val reason = if (env.clock() >= utterance.deadline()) utterance.endReason() else "stream_closed"
        val said = utterance.result()
        if (ignored > 0) env.trace("nativeai: ignored reason=noise n=$ignored")
        ignored = 0
        env.trace("nativeai: capture_end reason=$reason heard=${said != null} ms=${env.clock() - started}")
        if (said == null) return null
        live.finish(said)
        env.trace("nativeai: ask live=${live.asks} bytes=${said.encodeToByteArray().size}")
        return said
    }

    private suspend fun answer(words: String): NativeAiTurnResult {
        setPhase(NativeAiPhase.THINKING)
        val thinking = out.send { NativeAiFrames.vadEnd(it) } && out.send { NativeAiFrames.analyse(it) }
        env.trace("nativeai: vad_end analyse sent=$thinking")
        if (!thinking) return NativeAiTurnResult.GONE
        val text =
            coroutineScope {
                val again =
                    launch {
                        while (true) {
                            delay(talk.timing.analyseRepeatMs)
                            out.send { NativeAiFrames.analyse(it) }
                        }
                    }
                try {
                    talk.agent.answer(words)
                } finally {
                    again.cancel()
                }
            }
        return reply(text)
    }

    private suspend fun reply(text: String): NativeAiTurnResult {
        if (text.isBlank()) throw NativeAiException(NativeAiFailure.AGENT)
        setPhase(NativeAiPhase.ANSWERING)
        val chunks = NativeAiFrames.replyChunks(text)
        val frames = chunks.map { chunk -> { magic: Int -> NativeAiFrames.replyChunk(magic, chunk) } }
        val shown = out.sendAll(frames + NativeAiFrames::replyEnd)
        env.trace("nativeai: reply bytes=${text.encodeToByteArray().size} chunks=${chunks.size} sent=$shown")
        return if (shown) NativeAiTurnResult.ANSWERED else NativeAiTurnResult.GONE
    }

    /** The error screen of [failure]; the trace names the class of [cause] (never its message): an own bug shows. */
    private fun fail(
        failure: NativeAiFailure,
        cause: Exception,
    ): NativeAiTurnResult {
        env.trace("nativeai: error prompt=${failure.prompt.id} cause=${cause::class.simpleName}")
        return if (out.send { NativeAiFrames.prompt(it, failure.prompt) }) {
            NativeAiTurnResult.FAILED
        } else {
            NativeAiTurnResult.GONE
        }
    }
}
