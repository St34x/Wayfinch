// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.settings.FollowUpRearm
import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * After an answer the window goes back to listening (operator decision 2026-11-16): one ENTER with a fresh magic per
 * follow-up wait, so the firmware leaves its own prompt for his next words (diag continuous-5336: without it the
 * glasses show "Hold to speak"). When, by [NativeAiTiming.followUpRearm]: AFTER_COMPLETE [NativeAiTiming.rearmDelayMs]
 * after the glasses' STREAM_COMPLETE, or [NativeAiTiming.rearmFallbackMs] after the answer's end frame when
 * STREAM_COMPLETE never comes; ON_WORDS right before his first words go out; OFF never. In AFTER_COMPLETE and ON_WORDS
 * his first words of a follow-up never leave before the ENTER: words that come first send it at once. A new wake, the
 * end of the wait and the end of the session drop what is pending ([cancel]). One trace line per ENTER, no words.
 */
internal class NativeAiRearm(
    private val out: NativeAiOutbox,
    private val env: NativeAiEnv,
    private val scope: CoroutineScope,
) {
    private var mode = FollowUpRearm.OFF
    private var delayMs = 0L
    private var due = false
    private var timer: Job? = null

    /** The answer's end frame left and the window waits for a follow-up, with the window's [timing]. */
    fun answered(timing: NativeAiTiming) {
        cancel()
        mode = timing.followUpRearm
        delayMs = timing.rearmDelayMs
        due = mode != FollowUpRearm.OFF
        if (mode == FollowUpRearm.AFTER_COMPLETE) later(timing.rearmFallbackMs, "fallback")
    }

    /** The glasses' STREAM_COMPLETE: the answer is drawn. */
    fun streamComplete() {
        if (due && mode == FollowUpRearm.AFTER_COMPLETE) later(delayMs, "stream_complete")
    }

    /** His first words of the turn are about to go out: the ENTER goes first if it is still due. */
    fun words() {
        if (due) enter(0, "words")
    }

    /** Nothing more goes out for this wait: a new wake, the wait or the session ended. */
    fun cancel() {
        timer?.cancel()
        timer = null
        due = false
    }

    private fun later(
        ms: Long,
        via: String,
    ) {
        timer?.cancel()
        timer =
            scope.launch {
                delay(ms)
                timer = null
                enter(ms, via)
            }
    }

    private fun enter(
        ms: Long,
        via: String,
    ) {
        timer?.cancel()
        timer = null
        due = false
        val sent = out.send { NativeAiFrames.enter(it) }
        val what = if (sent) "ENTER" else "none"
        env.trace("nativeai: follow_up rearm=${mode.name.lowercase()} sent=$what delay_ms=$ms via=$via")
    }
}
