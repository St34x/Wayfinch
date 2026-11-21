// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.decodeIncoming
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** T1.24i "Atomic floor claim" (security F7): check, hand-off and raise in one step; a failed one raises nothing. */
class SeqFloorClaimTest {
    @Test
    fun `two cores on one floor, interleaved by a latch, hand seq 6 on once`() {
        val floor = SeqFloor(5)
        val cores = List(2) { SessionCore(floor, ::decodeIncoming).also { it.onText(Frames.welcome(6)) } }
        val bothRead = CountDownLatch(2)
        val claims = CopyOnWriteArrayList<Boolean>()
        val readers =
            cores.map { core ->
                Thread {
                    val step = core.onText(Frames.msgOut(6))
                    bothRead.countDown()
                    bothRead.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    claims += step is Step.Deliver && core.handOff(step) { true } == true
                }
            }
        readers.forEach(Thread::start)
        readers.forEach { it.join(WAIT_SECONDS * MILLIS) }
        assertEquals(2, claims.size, "both readers finished")
        assertEquals(1, claims.count { it }, "seq 6 handed on $claims")
        assertEquals(6L, floor.seq)
    }

    @Test
    fun `a failed hand-off leaves the floor, a later one raises it, a taken seq is not handed on`() {
        val floor = SeqFloor(5)
        assertEquals(false, floor.handOff(6) { false })
        assertEquals(5L, floor.seq, "the failed hand-off raised nothing")
        assertEquals(true, floor.handOff(6) { true })
        assertEquals(6L, floor.seq)
        var called = false
        assertNull(floor.handOff(6) { true.also { called = true } })
        assertFalse(called, "a seq at the floor is not handed on")
        assertEquals(false, floor.handOff(7) { false })
        assertEquals(6L, floor.seq)
    }

    @Test
    fun `a second hand-off of seq 6 waits on the floor while the first is inside send, then is skipped`() {
        val floor = SeqFloor(5)
        val inbox = CopyOnWriteArrayList<Long>()
        val inSend = CountDownLatch(1)
        val release = CountDownLatch(1)
        val results = arrayOfNulls<Boolean>(2)
        val first =
            Thread {
                results[0] =
                    floor.handOff(6) {
                        inSend.countDown()
                        release.await(WAIT_SECONDS, TimeUnit.SECONDS) && inbox.add(6)
                    }
            }
        val second = Thread { results[1] = floor.handOff(6) { inbox.add(6) } }
        first.start()
        assertTrue(inSend.await(WAIT_SECONDS, TimeUnit.SECONDS), "the first hand-off reached send")
        second.start()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        val settled = PARKED + Thread.State.TERMINATED
        while (second.state !in settled && System.nanoTime() < end) Thread.yield()
        val parked = second.state
        release.countDown()
        listOf(first, second).forEach { it.join(WAIT_SECONDS * MILLIS) }
        assertTrue(parked in PARKED, "the second hand-off waited on the floor's lock, state $parked")
        assertEquals(listOf(true, null), results.toList(), "first handed on, second skipped")
        assertEquals(listOf(6L), inbox.toList(), "seq 6 in the inbox once")
        assertEquals(6L, floor.seq)
    }

    private companion object {
        const val WAIT_SECONDS = 5L
        const val MILLIS = 1_000L
        val PARKED = setOf(Thread.State.BLOCKED, Thread.State.WAITING)
    }
}
