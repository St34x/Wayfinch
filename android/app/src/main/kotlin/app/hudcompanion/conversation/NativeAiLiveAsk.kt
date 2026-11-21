// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.delay

/**
 * His words on the window while he speaks (T1.461): every new text of the turn goes out as ASK with the WHOLE text so
 * far, at most one ASK every [gapMs]; a text that arrives inside the gap waits and goes out when the gap is over (only
 * the newest one). References (T1.461 survey): the unofficial local assistant `main.dart:257-267` (an ASK per partial,
 * more than 500 ms apart, full text), openCFW `even-ai.md:85-115` (the official app sends ASK again on every partial).
 */
internal class NativeAiLiveAsk(
    private val out: NativeAiOutbox,
    private val gapMs: Long,
    private val clock: () -> Long,
) {
    private var shown = ""
    private var pending = ""
    private var lastAt = NEVER

    /** How many ASK frames left in this turn. */
    var asks = 0
        private set

    /** The turn's text changed to [text]: it goes out now, or when the gap is over. */
    fun offer(text: String) {
        pending = if (text.isBlank() || text == shown) "" else text
        flush()
    }

    /** The clock time at which a waiting text is due; [Long.MAX_VALUE] when nothing waits. */
    fun dueAt(): Long =
        when {
            pending.isEmpty() -> Long.MAX_VALUE
            lastAt == NEVER -> clock()
            else -> lastAt + gapMs
        }

    /** Sends the waiting text if its time has come; false only when the frame did not leave. */
    fun flush(): Boolean {
        if (pending.isEmpty() || clock() < dueAt()) return true
        val text = pending
        pending = ""
        lastAt = clock()
        shown = text
        asks++
        return out.send { NativeAiFrames.ask(it, text) }
    }

    /** The final words: they go out (after the gap if needed) unless they are already on the window. */
    @Suppress("RedundantSuspendModifier") // detekt misses the suspend call to delay below
    suspend fun finish(text: String): Boolean {
        offer(text)
        if (pending.isEmpty()) return true
        delay(maxOf(0L, dueAt() - clock()))
        return flush()
    }

    private companion object {
        private const val NEVER = Long.MIN_VALUE
    }
}

/**
 * The words of this turn in [full], the whole text of the window's speech stream so far: what follows [before] (the
 * window's text when the turn began). When the provider revised the end of [before], the cut falls back to the last
 * word boundary of the common start, so no half word is kept.
 */
internal fun wordsAfter(
    before: String,
    full: String,
): String {
    val same = before.commonPrefixWith(full)
    val cut = if (same.length == before.length) same.length else same.lastIndexOf(' ') + 1
    return full.substring(cut).trim()
}
