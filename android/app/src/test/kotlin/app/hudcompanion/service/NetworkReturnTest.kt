// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.PriorityQueue

/**
 * T1.374 R1-4 and SEC-SPEC-16 (`NetworkFlapStaysUnderRateFloorTest`, the trigger half; the `HermesLink` floor is
 * T1.411): the baseline network asks nothing; a return or a switch asks at once; a flapping network asks at most once
 * per floor and never loses the last return. Events run on a fake clock.
 */
class NetworkReturnTest {
    /** Plays network events on a fake clock; an ask fires at its due time, as `postDelayed` would. */
    private class Clock(
        floorMs: Long = NetworkReturn.FLOOR_MS,
    ) {
        val gate = NetworkReturn(floorMs)
        val asks = mutableListOf<Long>()
        private val due = PriorityQueue<Long>()
        var now = 0L
            private set

        fun advanceTo(time: Long) {
            while (due.isNotEmpty() && due.peek() <= time) {
                now = due.poll()
                gate.asked(now)
                asks += now
            }
            now = time
        }

        fun available(
            network: Long,
            at: Long,
        ) {
            advanceTo(at)
            gate.available(network, now)?.let { due += now + it }
        }

        fun lost(
            network: Long,
            at: Long,
        ) {
            advanceTo(at)
            gate.lost(network)
        }
    }

    @Test
    fun `the network of the start asks nothing, a return after a loss asks at once`() {
        val clock = Clock()
        clock.gate.reset(WIFI)
        assertNull(clock.gate.available(WIFI, 0), "the platform's first callback is the baseline")
        clock.lost(WIFI, 10_000)
        clock.available(WIFI, 70_000)
        clock.advanceTo(70_000)
        assertEquals(listOf(70_000L), clock.asks, "one ask at the return, not after the backoff")
    }

    @Test
    fun `no network at the start, then one - asks at once`() {
        val clock = Clock()
        clock.gate.reset(null)
        clock.available(WIFI, 1_000)
        clock.advanceTo(1_000)
        assertEquals(listOf(1_000L), clock.asks)
    }

    @Test
    fun `a switch to another network asks, the same network again does not`() {
        val clock = Clock()
        clock.gate.reset(CELL)
        clock.available(CELL, 0)
        clock.available(WIFI, 20_000)
        clock.available(WIFI, 21_000)
        clock.advanceTo(30_000)
        assertEquals(listOf(20_000L), clock.asks)
    }

    @Test
    fun `the first report after a registration is the baseline even with another handle`() {
        val clock = Clock()
        clock.gate.reset(CELL)
        clock.available(WIFI, 0)
        clock.advanceTo(10_000)
        assertEquals(emptyList<Long>(), clock.asks, "the registration's own report asked")
        clock.lost(WIFI, 11_000)
        clock.available(WIFI, 12_000)
        clock.advanceTo(12_000)
        assertEquals(listOf(12_000L), clock.asks)
    }

    @Test
    fun `20 gain and loss cycles in 60 s stay at one ask per floor and the last return is served`() {
        val clock = Clock()
        clock.gate.reset(null)
        repeat(CYCLES) { i ->
            val at = i * CYCLE_MS
            clock.available(WIFI, at)
            clock.lost(WIFI, at + CYCLE_MS / 2)
        }
        val lastReturn = (CYCLES - 1) * CYCLE_MS
        clock.advanceTo(lastReturn + NetworkReturn.FLOOR_MS * 2)
        assertTrue(flapBoundHolds(clock.asks), "asks closer than the floor or over the bound: ${clock.asks}")
        assertTrue(clock.asks.last() >= lastReturn, "the last return got no ask: ${clock.asks}")
    }

    @Test
    fun `planted negative - without the floor the same flapping breaks the bound`() {
        val clock = Clock(floorMs = 0)
        clock.gate.reset(null)
        repeat(CYCLES) { i ->
            clock.available(WIFI, i * CYCLE_MS)
            clock.lost(WIFI, i * CYCLE_MS + CYCLE_MS / 2)
        }
        clock.advanceTo(CYCLES * CYCLE_MS)
        assertEquals(CYCLES, clock.asks.size)
        assertTrue(!flapBoundHolds(clock.asks), "the bound check let a floor-less trigger pass")
    }

    @Test
    fun `a new watch drops a waiting ask`() {
        val gate = NetworkReturn()
        gate.reset(null)
        assertEquals(0L, gate.available(WIFI, 0))
        gate.asked(0)
        gate.lost(WIFI)
        assertEquals(NetworkReturn.FLOOR_MS - 1_000, gate.available(WIFI, 1_000), "deferred to the floor's end")
        gate.reset(null)
        assertEquals(NetworkReturn.FLOOR_MS - 2_000, gate.available(WIFI, 2_000), "the floor holds over a new watch")
    }

    private fun flapBoundHolds(asks: List<Long>): Boolean {
        val spaced = asks.zipWithNext().all { (a, b) -> b - a >= NetworkReturn.FLOOR_MS }
        val span = asks.last() - asks.first()
        return spaced && asks.size <= span / NetworkReturn.FLOOR_MS + 1
    }

    private companion object {
        const val WIFI = 100L
        const val CELL = 200L
        const val CYCLES = 20
        const val CYCLE_MS = 3_000L
    }
}
