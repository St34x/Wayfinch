// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiEvent
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The phone part of the glasses' native AI window (T1.430b, T1.461 flow of the working references): "Hey Even"
 * (WAKE_UP) -> our ENTER and a heartbeat at once, then a heartbeat every [NativeAiTiming.heartbeatMs] until the window
 * ends, whatever the turn waits for -> one speech stream for the whole window (the mic stays armed) -> turns: his words
 * live as ASK, VAD_INFO, ANALYSE, the agent's answer as REPLY ([NativeAiTurn]). After an answer, with
 * [NativeAiTiming.continueAfterReply] the next utterance is the next turn in the same window (no turn limit); the
 * window goes back to listening with one ENTER ([NativeAiRearm]: after the glasses' STREAM_COMPLETE, or on his first
 * words); words he said while the agent worked are drained first ([drained]), so they never become the next question;
 * with no real phrase for [NativeAiTiming.followUpSilenceMs] (0 = Never) the speech stream stops and the answer stays
 * on the window (no EXIT, operator decision 2026-11-16; the glasses mic is left as it is: no reference proves a
 * mic-off frame that keeps the window); with it off the answer holds
 * [NativeAiTiming.replyHoldMs] with the heartbeat, then the phone sends EXIT; an error screen ([NativeAiFailure]) holds
 * with the heartbeat until the glasses' EXIT. A WAKE_UP in a hold starts the next turn. The glasses' EXIT, a double
 * tap, a lost link and [stop] end it at once.
 *
 * Every frame carries a fresh magic ([NativeAiOutbox]); the WAKE_UP's own magic is only traced. The first turn ends on
 * the speech provider's end of utterance plus [NativeAiTiming.silencePauseMs] of silence, with NO limit on how long he
 * speaks; [NativeAiTiming.noSpeechMs] without words closes it (no words at all: EXIT). The session holds the mic
 * ([MicLease]) from WAKE_UP to its end. Pure state machine on [ports]; no Android class. Every call comes on the thread
 * [scope] runs on (main). A trace line holds ids, sizes and counters only. After the session ended no frame leaves,
 * and no job of it is left.
 */
@Suppress("TooManyFunctions") // reason: one function per window step (wake, beat, stream, turns, hold, close), T1.461
internal class NativeAiSession(
    private val ports: NativeAiPorts,
    private val env: NativeAiEnv,
    private val scope: CoroutineScope,
) {
    private val state = MutableStateFlow(NativeAiPhase.IDLE)
    private var timing = NativeAiTiming()
    private val out =
        NativeAiOutbox(ports.glasses, { timing.chunkGapMs }, { busy }, { close(NativeAiEnd.LINK_LOST, false) })
    private var heartbeatJob: Job? = null
    private var talkJob: Job? = null
    private var speechJob: Job? = null
    private var words: Channel<SttEvent>? = null
    private val rearm = NativeAiRearm(out, env, scope)

    /** A turn runs (from its start to its result); its end gets one `turn_end` line. */
    private var turnOpen = false

    /** The window's speech text up to the last answer: the next turn's words are what follows it. */
    private var windowText = ""

    /** After an answer, until his next words are asked: a WAKE_UP now re-opens the window (ENTER) for a new turn. */
    private var awaitingFollowUp = false

    val phase: StateFlow<NativeAiPhase> = state

    /** True from WAKE_UP to the end: the display hold (T1.431) and approvals (T1.442) read this. */
    val busy: Boolean get() = state.value != NativeAiPhase.IDLE

    /** One decoded `0x07` event from the glasses. */
    fun onEvent(event: NativeAiEvent) {
        when (event) {
            is NativeAiEvent.WakeUp -> wake(event.magic)
            NativeAiEvent.Exit -> close(NativeAiEnd.GLASSES_EXIT, sendExit = false)
            NativeAiEvent.StreamComplete -> rearm.streamComplete()
            else -> Unit // ENTER echo, SCROLL, heartbeat echo: nothing to do
        }
    }

    fun onDoubleTap() = close(NativeAiEnd.DOUBLE_TAP, sendExit = true)

    fun onLinkLost() = close(NativeAiEnd.LINK_LOST, sendExit = false)

    /** The app or its service stops. */
    fun stop() = close(NativeAiEnd.STOPPED, sendExit = true)

    private fun wake(magic: Int) {
        val follow = state.value == NativeAiPhase.HOLDING || awaitingFollowUp
        when {
            busy && !follow -> env.trace("nativeai: wake ignored phase=${state.value}")
            !env.mic.acquire(MicOwner.NATIVE_AI) -> env.trace("nativeai: wake refused, mic is held")
            else -> start(follow, magic)
        }
    }

    private fun start(
        follow: Boolean,
        magic: Int,
    ) {
        val wokeAt = env.clock()
        talkJob?.cancel() // the hold, or the follow-up wait, of the turn before
        rearm.cancel()
        awaitingFollowUp = false
        if (turnOpen) env.trace("nativeai: turn_end reason=wake")
        turnOpen = false
        if (!follow) timing = env.timing
        state.value = NativeAiPhase.LISTENING
        env.trace("nativeai: wake follow=$follow")
        env.trace("nativeai: turn_start wake_magic=$magic follow=$follow")
        val entered = out.send { NativeAiFrames.enter(it) }
        env.trace("nativeai: enter sent=$entered magic=${out.lastMagic} ms=${env.clock() - wokeAt}")
        if (!entered) return
        if (!follow) startHeartbeat()
        if (!follow && timing.windowPageBeat) ports.glasses.window(true)
        converse(listenAll())
    }

    /** One heartbeat now, then one every [NativeAiTiming.heartbeatMs], counted from 1, until the window ends. */
    private fun startHeartbeat() {
        var count = 0
        if (!beat(++count)) return
        heartbeatJob =
            scope.launch {
                do {
                    delay(timing.heartbeatMs)
                } while (beat(++count))
            }
    }

    private fun beat(n: Int): Boolean =
        out.send { NativeAiFrames.heartbeat(it, n) }.also { sent ->
            env.trace("nativeai: ai_hb n=$n sent=$sent magic=${out.lastMagic}")
        }

    /** The window's one speech stream: its events, or its failure as the channel's close cause. */
    private fun listenAll(): ReceiveChannel<SttEvent> {
        words?.takeIf { speechJob?.isActive == true }?.let { return it }
        val channel = Channel<SttEvent>(Channel.UNLIMITED)
        words = channel
        speechJob = scope.launch { feed(channel) }
        return channel
    }

    // detekt misses the suspend calls inside (collect, send) and calls the catch of Exception unreachable, wrongly
    @Suppress("TooGenericExceptionCaught", "RedundantSuspendModifier", "UnreachableCatchBlock") // reason: see above
    private suspend fun feed(channel: Channel<SttEvent>) {
        try {
            ports.speech.transcribe(ports.audio.packets()).collect { channel.send(it) }
            channel.close()
        } catch (e: CancellationException) {
            channel.close()
            throw e
        } catch (e: Exception) {
            channel.close(e)
        }
    }

    private fun stopSpeech() {
        speechJob?.cancel()
        speechJob = null
        words = null
        windowText = ""
    }

    /** The turns of the window, one after the other, until one does not go on to the next. */
    private fun converse(heard: ReceiveChannel<SttEvent>) {
        talkJob =
            scope.launch {
                var guardMs = timing.noSpeechMs
                var followUp = false
                while (true) {
                    state.value = NativeAiPhase.LISTENING
                    val turn = NativeAiTurn(NativeAiTalk(ports.agent, out, env, timing), ::phaseOf, rearm::words)
                    turnOpen = true
                    val result = turn.run(heard, windowText, guardMs)
                    turnOpen = false
                    env.trace("nativeai: turn_end reason=${result.name.lowercase()}")
                    if (result != NativeAiTurnResult.ANSWERED || !timing.continueAfterReply) {
                        return@launch after(result, followUp)
                    }
                    windowText = drained(heard, turn.heard)
                    awaitingFollowUp = true
                    followUp = true
                    guardMs = timing.followUpSilenceMs
                    env.trace("nativeai: follow_up wait_ms=${if (guardMs > 0) guardMs.toString() else "never"}")
                    rearm.answered(timing)
                }
            }
    }

    /**
     * Words he said while the agent thought or answered are queued in the window's one stream; they must never become
     * the next question (operator decision 2026-11-18 (c), the 5901 log: re-arm via words 1 ms after the answer).
     * Before each follow-up wait the queue is emptied and the next turn's baseline moves to the newest window text. One
     * line of counts, never a word.
     */
    private fun drained(
        heard: ReceiveChannel<SttEvent>,
        baseline: String,
    ): String {
        var text = baseline
        var events = 0
        while (true) {
            val event = heard.tryReceive().getOrNull() ?: break
            events++
            if (event is SttEvent.Words) text = event.text
        }
        val stale = wordsAfter(baseline, text).split(' ').count { it.isNotBlank() }
        env.trace("nativeai: drained $stale stale words events=$events")
        return text
    }

    /** The turn's phase; his words being asked end the follow-up wait (a WAKE_UP no longer re-opens the window). */
    private fun phaseOf(next: NativeAiPhase) {
        if (next != NativeAiPhase.LISTENING) awaitingFollowUp = false
        state.value = next
    }

    private suspend fun after(
        result: NativeAiTurnResult,
        followUp: Boolean,
    ) {
        when (result) {
            NativeAiTurnResult.NO_SPEECH -> if (followUp) followUpOver() else close(NativeAiEnd.NO_SPEECH, true)
            NativeAiTurnResult.ANSWERED -> hold(timing.replyHoldMs)
            NativeAiTurnResult.FAILED -> hold(null)
            NativeAiTurnResult.GONE -> Unit
        }
    }

    /**
     * No words in the follow-up wait (operator decision 2026-11-16): the mic, its lease and the speech stream stop, the
     * phone sends no EXIT and the window keeps showing the answer with the heartbeat, until the glasses' EXIT; a wake
     * starts the next turn (ENTER, a new speech stream).
     */
    private suspend fun followUpOver() {
        awaitingFollowUp = false
        env.trace("nativeai: follow_up timeout s=${timing.followUpSilenceMs / MS_PER_S} mic=off window=kept")
        hold(null)
        env.mic.release(MicOwner.NATIVE_AI)
    }

    /**
     * The answer or the error screen stays up with the heartbeat; the speech stream stops. After an answer the phone
     * closes the window when [holdMs] (the reading time) is over; an error screen has no timer (spec F2 #18 "heartbeat
     * goes on until EXIT", T1.455): it stays until the glasses' EXIT or the next WAKE_UP.
     */
    @Suppress("RedundantSuspendModifier") // detekt misses the suspend call to delay below
    private suspend fun hold(holdMs: Long?) {
        state.value = NativeAiPhase.HOLDING
        rearm.cancel()
        stopSpeech()
        env.trace("nativeai: hold ms=${holdMs ?: "none"}")
        if (holdMs == null) return
        delay(holdMs)
        close(NativeAiEnd.HOLD_DONE, sendExit = true)
    }

    private fun close(
        reason: NativeAiEnd,
        sendExit: Boolean,
    ) {
        if (!busy) return
        if (turnOpen) env.trace("nativeai: turn_end reason=${reason.name.lowercase()}")
        turnOpen = false
        listOf(heartbeatJob, talkJob, speechJob).forEach { it?.cancel() }
        rearm.cancel()
        heartbeatJob = null
        talkJob = null
        speechJob = null
        words = null
        windowText = ""
        awaitingFollowUp = false
        // release first: the closing EXIT is best effort and must never keep the lease or the busy state
        env.mic.release(MicOwner.NATIVE_AI)
        state.value = NativeAiPhase.IDLE
        ports.glasses.window(false)
        if (sendExit) out.exit()
        env.trace("nativeai: end reason=$reason frames=${out.takeCount()}")
    }

    private companion object {
        private const val MS_PER_S = 1_000L
    }
}
