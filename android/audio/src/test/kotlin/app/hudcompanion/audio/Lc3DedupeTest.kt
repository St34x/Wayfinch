// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T1.453 (spec D-14, B-49): audio from both arms, the second copy of each packet dropped and counted. */
class Lc3DedupeTest {
    private fun packet(
        n: Int,
        tail: Int = 0,
    ) = ByteArray(Lc3Packets.PACKET_BYTES) { i -> if (i < 200) (n * 31 + i).toByte() else tail.toByte() }

    @Test
    fun `interleaved and skewed copies from the two arms pass once each`() {
        val dedupe = Lc3Dedupe()
        val left = List(6) { packet(it, tail = 1) }
        val right = List(6) { packet(it, tail = 2) } // same frames, other trailer
        val early = listOf(left[0], left[1], right[0], left[2], right[1], right[2], left[3], right[3])
        val arrivals = early + listOf(right[4], left[4], left[5], right[5])
        val passed = arrivals.filter(dedupe::fresh)
        assertEquals(6, passed.size)
        assertEquals(6L, dedupe.duplicates)
    }

    @Test
    fun `the driver's 200 B form and the 205 B form of one packet are the same packet`() {
        val dedupe = Lc3Dedupe()
        assertEquals(true, dedupe.fresh(packet(3)))
        assertEquals(false, dedupe.fresh(packet(3).copyOf(200)))
    }

    @Test
    fun `a packet older than the window passes again`() {
        val dedupe = Lc3Dedupe(window = 2)
        listOf(packet(0), packet(1), packet(2)).forEach { assertEquals(true, dedupe.fresh(it)) }
        assertEquals(true, dedupe.fresh(packet(0)))
        assertEquals(0L, dedupe.duplicates)
    }
}
