// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** T1.24b protocol rules without a socket: SAT-PL-60, SAT-PL-61, the welcome without `seq` (2026-10-17 note). */
class SessionCoreTest {
    private val decoded = mutableListOf<String>()
    private val counting: (String) -> CodecResult<Envelope> = { text ->
        decoded.add(text)
        decodeIncoming(text)
    }

    private fun core(floor: Long = 0) = SessionCore(SeqFloor(floor), counting)

    /** Feeds [texts]; each delivered frame is taken, as the connection does after handing it on. */
    private fun SessionCore.feed(vararg texts: String): List<Step> =
        texts.map { text -> onText(text).also { if (it is Step.Deliver) handOff(it) { true } } }

    private fun List<Step>.seqs() = filterIsInstance<Step.Deliver>().map { it.seq }

    /** A `welcome` with [resumeFrom], then a `msg.out` for each of [seqs]. */
    private fun connection(
        resumeFrom: Long,
        vararg seqs: Long,
    ): Array<String> = arrayOf(Frames.welcome(resumeFrom)) + seqs.map { Frames.msgOut(it) }

    @Test
    fun `SAT-PL-60 frames at or below the delivered floor are not delivered twice`() {
        val floor = SeqFloor(5)
        val first = SessionCore(floor, counting).feed(*connection(4, 4, 5, 6))
        val replay = SessionCore(floor, counting).feed(*connection(5, 5, 6, 7))
        assertEquals(listOf(6L, 7L), (first + replay).seqs())
        assertEquals(7L, floor.seq)
    }

    @Test
    fun `SAT-PL-60 the floor rises only for frames handed on, and the welcome is never acked`() {
        val core = core(5)
        assertTrue(core.onText(Frames.welcome(6)) is Step.Welcomed)
        assertNull(core.ackDue(), "the welcome asked for an ack")
        core.feed(Frames.msgOut(6), Frames.msgOut(7))
        assertEquals(7L, core.ackDue())
        assertNull(core.ackDue())
    }

    @Test
    fun `SAT-PL-60 any frame before the welcome is refused without processing`() {
        val refused = Step.Refuse(EndReason.NOT_WELCOMED)
        assertEquals(refused, core().onText(Frames.msgOut(1)))
        assertEquals(refused, core().onText(Frames.ping()))
        assertEquals(refused, core().onText(Frames.error()))
        val core = core()
        core.feed(Frames.ping(), Frames.msgOut(1))
        assertNull(core.ackDue())
    }

    @Test
    fun `F5 the first numbered frame must be resumeFrom - 5 then 6 ends with seq_order and leaves the floor`() {
        val floor = SeqFloor(4)
        val steps = SessionCore(floor, counting).feed(*connection(5, 6))
        assertEquals(Step.End(EndReason.SEQ_ORDER), steps.last())
        assertEquals(4L, floor.seq)
        val numberedError = core(4).feed(Frames.welcome(5), Frames.error(seq = 6))
        assertEquals(Step.End(EndReason.SEQ_ORDER), numberedError.last(), "an error with seq is numbered too")
    }

    @Test
    fun `F5 a gap is legal - 5 then 7 delivers both`() {
        assertEquals(listOf(5L, 7L), core(4).feed(*connection(5, 5, 7)).seqs())
    }

    @Test
    fun `F5 seq only rises on a connection - a repeat or a lower seq ends it at that frame`() {
        for (third in listOf(9L, 8L)) {
            val floor = SeqFloor(4)
            val steps = SessionCore(floor, counting).feed(*connection(5, 5, 9, third))
            assertEquals(Step.End(EndReason.SEQ_ORDER), steps.last(), "5, 9, $third")
            assertEquals(listOf(5L, 9L), steps.seqs())
            assertEquals(9L, floor.seq)
        }
    }

    @Test
    fun `F5 an ordered replay below the floor is skipped - floor 7, resumeFrom 6, then 6, 7, 8 delivers 8`() {
        val steps = core(7).feed(*connection(6, 6, 7, 8))
        assertEquals(listOf(Step.Skip, Step.Skip), steps.subList(1, 3))
        assertEquals(listOf(8L), steps.seqs())
    }

    @Test
    fun `a second welcome ends the connection`() {
        val steps = core().feed(Frames.welcome(1), Frames.welcome(1))
        assertEquals(Step.End(EndReason.SECOND_WELCOME), steps.last())
    }

    @Test
    fun `SAT-PL-61 a frame over the welcome's maxFrame is refused before the codec sees it`() {
        val core = core()
        core.feed(Frames.welcome(1, maxFrame = MAX_FRAME))
        val big = Frames.msgOut(1, "x".repeat(MAX_FRAME.toInt()))
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), core.onText(big))
        assertEquals(1, decoded.size, "frames the codec read")
    }

    @Test
    fun `SAT-PL-61 control - a frame of maxFrame bytes reaches the codec and is delivered`() {
        val core = core()
        core.feed(Frames.welcome(1, maxFrame = MAX_FRAME))
        val head = Frames.msgOut(1, "").length
        val exact = Frames.msgOut(1, "x".repeat(MAX_FRAME.toInt() - head))
        assertEquals(MAX_FRAME.toInt(), exact.encodeToByteArray().size)
        assertEquals(listOf(1L), core.feed(exact).seqs())
        assertEquals(2, decoded.size)
    }

    @Test
    fun `welcome without seq is taken by connection state, a gap after it is read without error`() {
        val steps = core(5).feed(Frames.welcome(9), Frames.msgOut(9), Frames.msgOut(10))
        assertEquals(9L, (steps.first() as Step.Welcomed).welcome.resumeFrom)
        assertEquals(listOf(9L, 10L), steps.seqs())
    }

    @Test
    fun `a codec refusal ends the connection with the refusal name only`() {
        val end = core().onText("""{"v":1}""") as Step.End
        assertEquals(EndReason.FRAME_REFUSED, end.reason)
        assertTrue(end.refusal != null)
    }

    @Test
    fun `the monotonic clock follows the nano counter, not the wall clock`() {
        var nanos = -1_000L
        val clock = monotonicClock { nanos }
        val first = clock()
        nanos += Duration.ofSeconds(5).toNanos()
        assertEquals(Duration.ofSeconds(5), Duration.between(first, clock()))
    }

    private companion object {
        const val MAX_FRAME = 300L
    }
}
