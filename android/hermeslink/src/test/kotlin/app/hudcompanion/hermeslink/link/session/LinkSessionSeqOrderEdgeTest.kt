// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.decodeIncoming
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Edges of the `seq` order rule (security F5): which frames count as numbered, what a skipped frame does to the
 * order, and that a connection ended for its order leaves the floor and the next connection alone.
 */
class LinkSessionSeqOrderEdgeTest {
    private val seqOrder = Step.End(EndReason.SEQ_ORDER)

    private fun core(floor: Long = 0) = SessionCore(SeqFloor(floor), ::decodeIncoming)

    /** Feeds [texts]; each delivered frame is taken, as the connection does after handing it on. */
    private fun SessionCore.feed(vararg texts: String): List<Step> =
        texts.map { text -> onText(text).also { if (it is Step.Deliver) handOff(it) { true } } }

    private fun SessionRig.welcomed(
        resumeFrom: Long,
        vararg frames: String,
    ): SessionRig {
        assertTrue(open())
        upgrade()
        text(Frames.welcome(resumeFrom), *frames)
        return this
    }

    private fun SessionRig.next(count: Int): List<Long?> {
        val taken = runBlocking { withTimeoutOrNull(WAIT_MILLIS) { session.incoming.take(count).toList() } }
        return taken.orEmpty().map { it.seq }
    }

    private fun SessionRig.none(): Boolean =
        runBlocking { withTimeoutOrNull(QUIET_MILLIS) { session.incoming.first() } } == null

    @Test
    fun `an error that carries seq is numbered - as the first frame it must be resumeFrom, and it is delivered`() {
        val steps = core(4).feed(Frames.welcome(5), Frames.error(seq = 5), Frames.msgOut(6))
        assertEquals(listOf(5L, 6L), steps.filterIsInstance<Step.Deliver>().map { it.seq })
    }

    @Test
    fun `an error with seq counts in the order - the same seq again or a lower one after it ends the connection`() {
        assertEquals(seqOrder, core(4).feed(Frames.welcome(5), Frames.error(seq = 5), Frames.msgOut(5)).last())
        assertEquals(seqOrder, core(4).feed(Frames.welcome(5), Frames.msgOut(5), Frames.error(seq = 5)).last())
        assertEquals(seqOrder, core(4).feed(Frames.welcome(5), Frames.msgOut(7), Frames.error(seq = 6)).last())
    }

    @Test
    fun `a first numbered frame below resumeFrom ends the connection too, not only one above it`() {
        val floor = SeqFloor(2)
        val steps = SessionCore(floor, ::decodeIncoming).feed(Frames.welcome(5), Frames.msgOut(4))
        assertEquals(seqOrder, steps.last())
        assertEquals(2L, floor.seq)
    }

    @Test
    fun `a frame skipped at the floor still counts in the order, so its repeat ends the connection`() {
        val steps = core(7).feed(Frames.welcome(6), Frames.msgOut(6), Frames.msgOut(7), Frames.msgOut(7))
        assertEquals(listOf(Step.Skip, Step.Skip), steps.subList(1, 3))
        assertEquals(seqOrder, steps.last())
    }

    @Test
    fun `frames without seq between numbered ones do not disturb the order`() {
        val steps = core().feed(Frames.welcome(5), Frames.msgOut(5), Frames.ping(), Frames.error(), Frames.msgOut(7))
        assertEquals(listOf(5L, 7L), steps.filterIsInstance<Step.Deliver>().map { it.seq })
        assertEquals(Step.Pong, steps[2])
        assertEquals(Step.Skip, steps[3])
    }

    @Test
    fun `a welcome with no numbered frame after it is no order violation`() {
        assertTrue(core(3).feed(Frames.welcome(9)).single() is Step.Welcomed)
    }

    @Test
    fun `seq_order over a connection - one fixed log line, the socket cancelled, one decision, the floor kept`() {
        val rig = SessionRig(ackDelayMillis = LONG_MILLIS).welcomed(FIVE, Frames.msgOut(FIVE), Frames.msgOut(NINE))
        rig.text(Frames.msgOut(EIGHT, "late-frame-text"), Frames.msgOut(TEN))
        assertEquals(listOf(FIVE, NINE), rig.next(2))
        assertTrue(rig.none(), "a frame after the order violation was delivered")
        assertEquals(NINE, rig.floor.seq)
        assertEquals(1, rig.decisions.size)
        assertTrue(rig.socket.cancelled)
        assertEquals("link: ended seq_order", rig.log.last())
        assertFalse(rig.log.any { "late-frame-text" in it || EIGHT.toString() in it }, rig.log.toString())
        assertEquals(emptyList<Long>(), rig.acks(), "an ack went out after the end")
    }

    @Test
    fun `after seq_order the next connection starts its own order, a lower resumeFrom is fine above the floor`() {
        val rig = SessionRig(ackDelayMillis = LONG_MILLIS).welcomed(FIVE, Frames.msgOut(FIVE), Frames.msgOut(NINE))
        rig.text(Frames.msgOut(EIGHT))
        assertEquals(listOf(FIVE, NINE), rig.next(2))
        rig.failed()
        assertTrue(rig.open())
        rig.upgrade()
        assertTrue("\"lastAckedSeq\":$NINE" in rig.socket.sent.first(), rig.socket.sent.first())
        rig.text(Frames.welcome(THREE), Frames.msgOut(THREE), Frames.msgOut(FOUR), Frames.msgOut(TEN))
        assertEquals(listOf(TEN), rig.next(1))
        assertEquals(TEN, rig.floor.seq)
        assertEquals(1, rig.decisions.size, "the second connection ended")
    }

    private companion object {
        const val QUIET_MILLIS = 200L
        const val WAIT_MILLIS = 3_000L
        const val LONG_MILLIS = 60_000L
        const val THREE = 3L
        const val FOUR = 4L
        const val FIVE = 5L
        const val EIGHT = 8L
        const val NINE = 9L
        const val TEN = 10L
    }
}
