// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.24b edges: ack coalescing and timing, the floor across connections, the full incoming channel. */
class LinkSessionAckEdgeTest {
    private fun SessionRig.welcomed(
        vararg frames: String,
        resumeFrom: Long = 1,
    ): SessionRig {
        assertTrue(open())
        upgrade()
        text(Frames.welcome(resumeFrom), *frames)
        return this
    }

    private fun SessionRig.helloFloor(): String = socket.sent.first()

    private fun SessionRig.next(count: Int): List<Long?> {
        val taken = runBlocking { withTimeoutOrNull(WAIT_MILLIS) { session.incoming.take(count).toList() } }
        return taken.orEmpty().map { it.seq }
    }

    private fun SessionRig.none(): Boolean =
        runBlocking { withTimeoutOrNull(QUIET_MILLIS) { session.incoming.first() } } == null

    @Test
    fun `a burst of frames gets one ack for the last one, a later frame gets the next`() {
        val rig = SessionRig(ackDelayMillis = ACK_MILLIS).welcomed(Frames.msgOut(1), Frames.msgOut(2), Frames.msgOut(3))
        assertEquals(listOf(3L), rig.acksWhen { it.isNotEmpty() })
        Thread.sleep(SETTLE_MILLIS)
        assertEquals(listOf(3L), rig.acks())
        rig.text(Frames.msgOut(4))
        assertEquals(listOf(3L, 4L), rig.acksWhen { it.size >= 2 })
    }

    @Test
    fun `frames at or below the hello floor are never acked, the first newer frame is`() {
        val rig = SessionRig(floor = 5, ackDelayMillis = ACK_MILLIS)
        rig.welcomed(Frames.msgOut(4), Frames.msgOut(5), resumeFrom = 4)
        Thread.sleep(SETTLE_MILLIS)
        assertEquals(emptyList<Long>(), rig.acks())
        rig.text(Frames.msgOut(6))
        assertEquals(listOf(6L), rig.acksWhen { it.isNotEmpty() })
    }

    @Test
    fun `no ack goes out once the connection ended, and the next hello carries the delivered floor`() {
        val rig = SessionRig(ackDelayMillis = SETTLE_MILLIS).welcomed(Frames.msgOut(1), Frames.msgOut(2))
        rig.closing(GOING_AWAY)
        Thread.sleep(SETTLE_MILLIS * 2)
        assertEquals(emptyList<Long>(), rig.acks())
        assertTrue(rig.open())
        rig.upgrade()
        assertTrue("\"lastAckedSeq\":2" in rig.helloFloor(), rig.helloFloor())
        assertEquals(2L, rig.floor.seq)
    }

    @Test
    fun `a replay after a reconnect delivers only what the first connection did not`() {
        val rig = SessionRig(ackDelayMillis = LONG_MILLIS).welcomed(Frames.msgOut(1), Frames.msgOut(2))
        rig.failed()
        assertTrue(rig.open())
        rig.upgrade()
        rig.text(Frames.welcome(1), Frames.msgOut(1), Frames.msgOut(2), Frames.msgOut(3))
        assertEquals(listOf(1L, 2L, 3L), rig.next(3))
        assertTrue(rig.none(), "a replayed frame was delivered twice")
        assertEquals(3L, rig.floor.seq)
    }

    @Test
    fun `the 513th unread frame ends the connection without an ack and the dropped frame comes back on replay`() {
        val rig = SessionRig(ackDelayMillis = LONG_MILLIS).welcomed(*frames(1..CAPACITY))
        assertEquals(emptyList<Any>(), rig.decisions.toList())
        rig.text(Frames.msgOut(CAPACITY + 1L))
        assertTrue(rig.socket.cancelled)
        assertEquals(1, rig.decisions.size)
        assertTrue("link: ended backlog_full" in rig.log)
        assertEquals(CAPACITY.toLong(), rig.floor.seq)
        assertEquals((1L..CAPACITY).toList(), rig.next(CAPACITY))
        assertEquals(emptyList<Long>(), rig.acks())
        assertTrue(rig.open())
        rig.upgrade()
        assertTrue("\"lastAckedSeq\":$CAPACITY" in rig.helloFloor(), rig.helloFloor())
        rig.text(Frames.welcome(CAPACITY + 1L), Frames.msgOut(CAPACITY + 1L))
        assertEquals(listOf(CAPACITY + 1L), rig.next(1))
    }

    @Test
    fun `a lower seq after a higher one ends the connection with seq_order, not delivered late`() {
        val rig = SessionRig(ackDelayMillis = LONG_MILLIS).welcomed(Frames.msgOut(9), Frames.msgOut(8), resumeFrom = 9)
        assertEquals(listOf(9L), rig.next(1))
        assertTrue(rig.none())
        assertEquals(9L, rig.floor.seq)
        assertTrue("link: ended seq_order" in rig.log, rig.log.toString())
        assertTrue(rig.socket.cancelled)
        assertEquals(1, rig.decisions.size)
    }

    private fun frames(seqs: IntRange): Array<String> = seqs.map { Frames.msgOut(it.toLong()) }.toTypedArray()

    private companion object {
        const val ACK_MILLIS = 100L
        const val SETTLE_MILLIS = 300L
        const val QUIET_MILLIS = 200L
        const val WAIT_MILLIS = 3_000L
        const val LONG_MILLIS = 60_000L
        const val GOING_AWAY = 1001
        const val CAPACITY = 512
    }
}
