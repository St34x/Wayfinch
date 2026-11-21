// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.log.GlassesLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The reconnect timer on the main dispatcher of [scope]: [run] and the cancel both belong to the main looper. */
internal class ScopeTimer(
    private val scope: CoroutineScope,
) : ReconnectTimer {
    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val job =
            scope.launch {
                delay(delayMs)
                run()
            }
        return { job.cancel() }
    }
}

/**
 * The one [GlassesLog] of the app (sec-N4): each already masked line goes to [sink] unchanged; this class adds no
 * device name, address, serial or text. The default sink keeps the newest lines in memory and (spec B-73) appends
 * each line to `files/glasses-log.jsonl` as `{"ts","up","ev":"glasses","msg"}` ([DropLog.glassesText]) in every build.
 */
internal class GlassesLines(
    private val sink: (String) -> Unit = {
        remember(it)
        DropLog.glassesText(it)
    },
) : GlassesLog {
    override fun line(text: String) = sink(text)

    companion object {
        const val MAX_LINES = 100
        private val kept = ArrayDeque<String>()

        @Synchronized
        private fun remember(line: String) {
            kept.addLast(line)
            while (kept.size > MAX_LINES) kept.removeFirst()
        }

        @Synchronized
        fun recent(): List<String> = kept.toList()
    }
}

/**
 * T1.458: the voice chain's trace sink (debug and prototype builds wire it; the release build has no voice chain):
 * each line goes through [JsonLine.safeText] (B-75: no transcript, answer, key or token, addresses masked) and then
 * into [GlassesLines], so it lands in `files/glasses-log.jsonl` and the log export.
 */
internal object VoiceLog {
    private val lines = GlassesLines()

    fun line(text: String) = lines.line(JsonLine.safeText(text))
}
