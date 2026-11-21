// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.glasses.gate.NativeAiFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * The frames of one session, one counter of them: a frame leaves only while [isOpen] holds, a frame that does not
 * leave means the link is gone ([gone] runs once per such frame). Every frame gets a fresh magic when it is sent: 1,
 * 2, ... 255, then 1 again, never 0 and never the WAKE_UP's own (T1.461 survey: open-g2-hub `even_ai.dart:161-190`
 * `link.nextMagic()` per frame, even-g2-protocol `next_magic()`, the unofficial local assistant `_nextMsgId()`).
 */
internal class NativeAiOutbox(
    private val glasses: NativeAiGlasses,
    private val gapMs: () -> Long,
    private val isOpen: () -> Boolean,
    private val gone: () -> Unit,
) {
    /** The magic of the frame built last (0 before the first). */
    var lastMagic = 0
        private set
    private var frames = 0

    private fun nextMagic(): Int {
        lastMagic = if (lastMagic >= MAX_MAGIC) 1 else lastMagic + 1
        return lastMagic
    }

    /** Builds the frame with the next magic and sends it; false = it did not leave (or the session ended). */
    fun send(build: (Int) -> ByteArray): Boolean {
        if (!isOpen()) return false
        val left = attempt(build(nextMagic()))
        if (left) frames++ else gone()
        return left
    }

    /**
     * The glasses port's answer, where a port that throws counts as a frame that did not leave (the link is gone). The
     * exception is dropped unread: its message never reaches a trace, a frame or a log. A cancellation goes on (it is
     * caught first; detekt's UnreachableCatchBlock calls the catch of Exception unreachable, wrongly).
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "UnreachableCatchBlock") // reason: link loss, no text
    private fun attempt(frame: ByteArray): Boolean =
        try {
            glasses.send(frame)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

    /** The frames of one text, [gapMs] apart, each with its own magic; false as soon as one does not leave. */
    @Suppress("RedundantSuspendModifier") // detekt misses the suspend call to delay below
    suspend fun sendAll(builds: List<(Int) -> ByteArray>): Boolean {
        for ((index, build) in builds.withIndex()) {
            if (index > 0) delay(gapMs())
            if (!send(build)) return false
        }
        return true
    }

    /** The closing EXIT, best effort: the link may be gone. */
    fun exit() {
        if (attempt(NativeAiFrames.exit(nextMagic()))) frames++
    }

    /** The number of frames that left since the last call. */
    fun takeCount(): Int = frames.also { frames = 0 }

    private companion object {
        private const val MAX_MAGIC = 255
    }
}
