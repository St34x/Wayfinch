// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.sgcs.Frames.hub
import app.hudcompanion.g2driver.sgcs.Frames.intField
import app.hudcompanion.g2driver.sgcs.Frames.packet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * T1.424: seeded fuzz of the driver's notification readers (SEC-364 E4 recipe: 2 seeds x 600 frames of random bytes,
 * mutated touch frames and random SysEvent bodies). Each frame goes through the touch path, a walk of every nested
 * field, and, cut to one packet with a randomised header, through the transport receiver: no frame may throw.
 */
class FrameFuzzTest {
    private val seeds =
        listOf(hub(intField(1, 9) + intField(2, 2)), hub(intField(1, 9) + intField(2, 1)), hub(intField(1, 10)))

    private class Tally {
        val exceptions = sortedMapOf<String, Int>()
        var touches = 0
        var packets = 0
        var shortLast = 0

        fun guarded(work: () -> Unit) {
            try {
                work()
            } catch (e: RuntimeException) {
                val top = e.stackTrace.firstOrNull { it.className.startsWith("app.") }
                val where = "${e.javaClass.simpleName} at ${top?.className?.substringAfterLast('.')}.${top?.methodName}"
                exceptions[where] = (exceptions[where] ?: 0) + 1
            }
        }
    }

    private fun frame(
        rnd: Random,
        i: Int,
    ): ByteArray =
        when (i % 3) {
            0 -> {
                rnd.nextBytes(rnd.nextInt(0, 300))
            }

            1 -> {
                seeds[rnd.nextInt(seeds.size)].copyOf().also { f ->
                    repeat(rnd.nextInt(1, 4)) { f[rnd.nextInt(f.size)] = rnd.nextInt(256).toByte() }
                }
            }

            else -> {
                hub(rnd.nextBytes(rnd.nextInt(0, 40)))
            }
        }

    /** The payload as one packet; length, packet count and serial bytes are randomised in half of the frames. */
    private fun transport(
        rnd: Random,
        payload: ByteArray,
    ): ByteArray {
        val out = packet(payload.copyOf(minOf(payload.size, 200)))
        if (rnd.nextBoolean()) {
            out[3] = (if (rnd.nextBoolean()) rnd.nextInt(0, 3) else rnd.nextInt(256)).toByte()
            out[4] = rnd.nextInt(1, 4).toByte()
            out[5] = rnd.nextInt(1, 4).toByte()
        }
        return out
    }

    private fun run(seed: Int): Tally {
        val rnd = Random(seed)
        val receiver = DriverReaders.newReceiver()
        val tally = Tally()
        repeat(FRAMES) { i ->
            val payload = frame(rnd, i)
            tally.guarded { if (DriverReaders.touch(payload) != null) tally.touches++ }
            tally.guarded { DriverReaders.walk(payload) }
            val wire = transport(rnd, payload)
            if (wire[4] == wire[5] && (wire[3].toInt() and 0xFF) < 2) tally.shortLast++
            tally.guarded { if (DriverReaders.packet(receiver, wire) != null) tally.packets++ }
        }
        println(
            "fuzz seed=$seed frames=$FRAMES touches=${tally.touches} packets=${tally.packets} " +
                "shortLastPackets=${tally.shortLast} exceptions=${tally.exceptions}",
        )
        return tally
    }

    @Test
    fun `seed 1 - 600 frames, no exception`() = assertClean(run(1))

    @Test
    fun `seed 2 - 600 frames, no exception`() = assertClean(run(2))

    private fun assertClean(tally: Tally) {
        assertEquals(emptyMap<String, Int>(), tally.exceptions)
        assertTrue(tally.touches > 0 && tally.packets > 0 && tally.shortLast > 0, "the fuzz reached every path")
    }

    private companion object {
        const val FRAMES = 600
    }
}
