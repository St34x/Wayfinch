// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.decodeIncoming
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * T1.24i: the floor rises only after the frame is in the inbox. A failing hand-off is held open by a latch while the
 * ack timer, or a second connection on the same floor, reads the floor: neither may act on a frame that never
 * reached the inbox (an acked frame is gone from the server's outbox).
 */
class SeqFloorHandOffRaceTest {
    private fun welcomed(floor: SeqFloor) =
        SessionCore(floor, ::decodeIncoming).also { check(it.onText(Frames.welcome(6)) is Step.Welcomed) }

    /** Hands [step] on into [inbox] when it is a [Step.Deliver]: the hand-off's result, or null to skip. */
    private fun SessionCore.into(
        step: Step,
        inbox: MutableList<Long>,
    ): Boolean? = (step as? Step.Deliver)?.let { deliver -> handOff(deliver) { inbox.add(deliver.seq) } }

    /** Runs a hand-off of [step] on its own thread that fails once [release] opens; [entered] opens inside it. */
    private fun SessionCore.failingHandOff(
        step: Step.Deliver,
        entered: CountDownLatch,
        release: CountDownLatch,
    ): Pair<Thread, AtomicReference<Boolean?>> {
        val result = AtomicReference<Boolean?>(null)
        val thread =
            Thread {
                val handed =
                    handOff(step) {
                        entered.countDown()
                        release.await(WAIT, SECONDS)
                        false
                    }
                result.set(handed)
            }
        return thread.apply { start() } to result
    }

    @Test
    fun `the ack timer during a failing hand-off acks nothing, and the replay delivers the frame`() {
        val floor = SeqFloor(5)
        val core = welcomed(floor)
        val entered = CountDownLatch(1)
        val acked = CountDownLatch(1)
        val (reader, handed) = core.failingHandOff(core.onText(Frames.msgOut(6)) as Step.Deliver, entered, acked)
        assertTrue(entered.await(WAIT, SECONDS), "the hand-off started")
        val ack = core.ackDue()
        acked.countDown()
        reader.join(WAIT * MILLIS)
        assertNull(ack, "no ack for a frame that is not in the inbox")
        assertEquals(false, handed.get())
        assertEquals(5L, floor.seq, "the next hello's lastAckedSeq")
        val replay = welcomed(floor)
        val inbox = CopyOnWriteArrayList<Long>()
        assertEquals(true, replay.into(replay.onText(Frames.msgOut(6)), inbox))
        assertEquals(listOf(6L), inbox)
        assertEquals(6L, replay.ackDue())
    }

    @Test
    fun `a second connection during a failing hand-off delivers that seq itself, nothing is skipped`() {
        val floor = SeqFloor(5)
        val (a, b) = welcomed(floor) to welcomed(floor)
        val entered = CountDownLatch(1)
        val read = CountDownLatch(1)
        val (reader, handed) = a.failingHandOff(a.onText(Frames.msgOut(6)) as Step.Deliver, entered, read)
        assertTrue(entered.await(WAIT, SECONDS), "the hand-off started")
        val sixOnB = b.onText(Frames.msgOut(6))
        read.countDown()
        reader.join(WAIT * MILLIS)
        val inbox = CopyOnWriteArrayList<Long>()
        b.into(sixOnB, inbox)
        b.into(b.onText(Frames.msgOut(7)), inbox)
        assertEquals(false, handed.get())
        assertEquals(listOf(6L, 7L), inbox, "every frame reached the inbox once")
        assertEquals(7L, floor.seq)
    }

    private companion object {
        const val WAIT = 5L
        const val MILLIS = 1_000L
        val SECONDS = TimeUnit.SECONDS
    }
}
