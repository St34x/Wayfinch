// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.vad

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Silero's stream detector (`SlieroVadDetector` port) with the survey's defaults: open 0.5 / close 0.35, speech must
 * last 250 ms (8 windows of 32 ms) before it starts, and it ends 600 ms (19 windows) after the first window below the
 * close threshold, unless a window at the open threshold comes back first.
 */
class VadDetectorTest {
    /** A model whose probability for window n is [script] (n); counts the windows and the resets. */
    private class Scripted(
        private val script: (Int) -> Float,
    ) : VadModel {
        var calls = 0
        var resets = 0

        override fun probability(window: FloatArray): Float = script(calls++)

        override fun reset() {
            resets++
        }
    }

    private fun run(
        detector: VadDetector,
        windows: Int,
    ): Map<Int, VadEvent> =
        (0 until windows).mapNotNull { n -> detector.accept(FloatArray(512))?.let { n to it } }.toMap()

    @Test
    fun `speech starts on its 8th window at the open threshold and ends 19 windows after it fell below close`() {
        val model = Scripted { n -> if (n in 100..199) 0.9f else 0.1f }
        val events = run(VadDetector(model, VadSettings()), 300)
        assertEquals(mapOf(107 to VadEvent.START, 219 to VadEvent.END), events)
    }

    @Test
    fun `short noise bursts under 250 ms never start speech`() {
        val model = Scripted { n -> if (n % 10 < 7) 0.99f else 0.0f }
        assertEquals(emptyMap<Int, VadEvent>(), run(VadDetector(model, VadSettings()), 200))
    }

    @Test
    fun `a pause shorter than the hangover keeps the speech going, a window between the thresholds does not end it`() {
        // 18 windows below close (576 ms, under the 600 ms hangover), then speech, then p between close and open
        val model =
            Scripted { n ->
                when (n) {
                    in 0..9 -> 0.9f
                    in 10..27 -> 0.1f
                    in 28..29 -> 0.9f
                    else -> 0.4f
                }
            }
        val events = run(VadDetector(model, VadSettings()), 200)
        assertEquals(mapOf(7 to VadEvent.START), events)
    }

    @Test
    fun `the hangover setting moves the end and min speech 0 starts on the first window`() {
        val model = Scripted { n -> if (n == 0) 0.6f else 0.2f }
        val settings = VadSettings(minSpeechMs = 0, hangoverMs = 1_200)
        val events = run(VadDetector(model, settings), 100)
        assertEquals(mapOf(0 to VadEvent.START, 39 to VadEvent.END), events) // 1, then 1200 / 32 = 37.5 -> 38 more
    }

    @Test
    fun `reset forgets the speech and the model state`() {
        val model = Scripted { 0.9f }
        val detector = VadDetector(model, VadSettings(minSpeechMs = 0))
        assertEquals(VadEvent.START, detector.accept(FloatArray(512)))
        detector.reset()
        assertEquals(1, model.resets)
        assertEquals(VadEvent.START, detector.accept(FloatArray(512)))
        assertNull(detector.accept(FloatArray(512)))
    }
}
