// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import app.hudcompanion.protocol.codec.CodecResult
import app.hudcompanion.protocol.codec.decodeIncoming
import app.hudcompanion.protocol.generated.Envelope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SAT-PL-61 edges: `maxFrame` counts UTF-8 bytes, not UTF-16 units, and binds only after the `welcome`. */
class SessionFrameSizeEdgeTest {
    private val decoded = mutableListOf<String>()
    private val counting: (String) -> CodecResult<Envelope> = { text ->
        decoded.add(text)
        decodeIncoming(text)
    }
    private val head = Frames.msgOut(1, "").length

    private fun welcomed(maxFrame: Long): SessionCore =
        SessionCore(SeqFloor(0), counting).also { check(it.onText(Frames.welcome(1, maxFrame)) is Step.Welcomed) }

    private fun SessionCore.read(text: String): Step =
        onText(text).also { if (it is Step.Deliver) handOff(it) { true } }

    private fun bytes(text: String) = text.encodeToByteArray().size

    @Test
    fun `a frame of maxFrame bytes with two-byte characters is delivered, one byte more is refused unread`() {
        val max = head + 2 * PAIRS
        val exact = Frames.msgOut(1, TWO_BYTE.repeat(PAIRS))
        assertEquals(max, bytes(exact))
        assertTrue(exact.length < max, "the UTF-16 length is below the byte count")
        val core = welcomed(max.toLong())
        assertTrue(core.read(exact) is Step.Deliver)
        val over = Frames.msgOut(2, TWO_BYTE.repeat(PAIRS) + "x")
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), core.read(over))
        assertEquals(2, decoded.size, "the welcome and the exact frame only")
    }

    @Test
    fun `a frame whose UTF-16 length fits maxFrame but whose UTF-8 bytes do not is refused unread`() {
        val max = head + THREE_BYTE_CHARS
        val frame = Frames.msgOut(1, THREE_BYTE.repeat(THREE_BYTE_CHARS))
        assertTrue(frame.length <= max && bytes(frame) > max)
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), welcomed(max.toLong()).read(frame))
        assertEquals(1, decoded.size, "only the welcome reached the codec")
    }

    @Test
    fun `a frame of surrogate pairs counts four bytes per pair at the limit`() {
        val frame = Frames.msgOut(1, EMOJI.repeat(PAIRS))
        assertEquals(head + 4 * PAIRS, bytes(frame))
        assertTrue(welcomed((head + 4 * PAIRS).toLong()).read(frame) is Step.Deliver)
        val tight = welcomed((head + 4 * PAIRS - 1).toLong())
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), tight.read(frame))
    }

    @Test
    fun `the welcome itself is read before any maxFrame exists, even when it is longer than the limit it announces`() {
        val core = SessionCore(SeqFloor(0), counting)
        val welcome = Frames.welcome(1, maxFrame = SMALL_MAX)
        assertTrue(welcome.length > SMALL_MAX)
        assertTrue(core.onText(welcome) is Step.Welcomed)
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), core.read(Frames.ping()))
    }

    @Test
    fun `maxFrame of 1 refuses every frame after the welcome, the schema maximum lets ordinary frames through`() {
        val wide = welcomed(SCHEMA_MAX)
        assertTrue(wide.read(Frames.msgOut(1)) is Step.Deliver)
        assertTrue(wide.read(Frames.msgOut(2, "x".repeat(BIG_TEXT))) is Step.Deliver)
        assertEquals(Step.End(EndReason.OVER_MAX_FRAME), welcomed(1).read(Frames.ping()))
    }

    private companion object {
        const val SCHEMA_MAX = 1_048_576L
        const val PAIRS = 50
        const val THREE_BYTE_CHARS = 30
        const val SMALL_MAX = 10L
        const val BIG_TEXT = 2_000
        const val TWO_BYTE = "é"
        const val THREE_BYTE = "€"
        const val EMOJI = "😀"
    }
}
