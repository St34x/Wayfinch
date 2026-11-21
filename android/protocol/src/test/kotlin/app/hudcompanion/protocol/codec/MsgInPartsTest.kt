// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Envelope
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInOrigin
import app.hudcompanion.protocol.generated.MsgInStt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A `msg.in` text of any length (T1.454): no 2000-byte cut; a long text is split on code points into parts. */
class MsgInPartsTest {
    private val firstId = "01JABCDEFGHJKMNPQRSTVWXYZ1"

    private fun textOf(bytes: Int): String {
        // a mix of 1-, 2-, 3- and 4-byte code points, padded with ASCII
        val unit = "a\u00e9\u20ac\uD83D\uDE00"
        val width = unit.encodeToByteArray().size
        val text = unit.repeat(bytes / width) + "b".repeat(bytes % width)
        check(text.encodeToByteArray().size == bytes)
        return text
    }

    /** Every part as the codec sends it, decoded back: the bodies the server receives. */
    private fun roundTrip(body: MsgInBody): List<MsgInBody> =
        msgInParts(body, firstId).mapIndexed { i, part ->
            val id = if (i == 0) firstId else "01JABCDEFGHJKMNPQRSTVWX${(100 + i).toString().padStart(3, '0')}"
            val sent = encodeOutgoing(Envelope(v = 1, id = id, ts = FRAME_TS, body = part))
            val text = (sent as? CodecResult.Ok)?.value ?: error("part $i refused: $sent")
            val back = inspect(text, Direction.D2S)
            ((back as? CodecResult.Ok)?.value ?: error("part $i not decoded: $back")).body as MsgInBody
        }

    @Test
    fun `no 2000-byte cut of msg_in text is left in the codec table`() {
        assertEquals(MSG_IN_PART_BYTES, byteLimits["msg.in:text"])
        assertEquals(2048, MSG_IN_PART_BYTES)
    }

    @Test
    fun `a 10 000-byte text round-trips through the codec as parts and joins to itself`() {
        val text = textOf(10_000)
        val parts = roundTrip(MsgInBody(text, MsgInOrigin.WAKE))
        assertEquals(5, parts.size)
        assertEquals(text, parts.joinToString("") { it.text })
        parts.forEachIndexed { i, p ->
            assertEquals(i.toLong(), p.part)
            assertEquals(if (i == 0) null else firstId, p.partOf)
            assertEquals(if (i == parts.lastIndex) null else false, p.final)
            assertTrue(p.text.encodeToByteArray().size <= MSG_IN_PART_BYTES)
        }
    }

    @Test
    fun `a 200 000-byte text round-trips whole`() {
        val text = textOf(200_000)
        val parts = roundTrip(MsgInBody(text, MsgInOrigin.TYPED))
        assertEquals(text, parts.joinToString("") { it.text })
        assertEquals((200_000 + MSG_IN_PART_BYTES - 1) / MSG_IN_PART_BYTES, parts.size)
    }

    @Test
    fun `a text of 2048 bytes is one frame without part fields, 2049 bytes are two parts`() {
        val one = roundTrip(MsgInBody("\u20ac".repeat(682) + "ab", MsgInOrigin.PTT))
        assertEquals(1, one.size)
        assertNull(one[0].part)
        assertNull(one[0].final)
        val two = roundTrip(MsgInBody("x".repeat(2049), MsgInOrigin.PTT))
        assertEquals(listOf(2048, 1), two.map { it.text.length })
    }

    @Test
    fun `a split never cuts a surrogate pair or a multi-byte character`() {
        val text = "a" + "\uD83D\uDE00".repeat(1000) // 4001 bytes: a byte boundary falls inside an emoji
        val pieces = splitUtf8(text)
        assertEquals(text, pieces.joinToString(""))
        pieces.forEach {
            assertFalse(it.first().isLowSurrogate(), "a piece starts with half an emoji")
            assertFalse(it.last().isHighSurrogate(), "a piece ends with half an emoji")
            assertTrue(it.encodeToByteArray().size <= MSG_IN_PART_BYTES)
        }
    }

    @Test
    fun `stt and langHint ride on part 0 only and origin is on every part`() {
        val stt = MsgInStt("01JABCDEFGHJKMNPQRSTVWXYZ2", "soniox", 60_000)
        val parts = msgInParts(MsgInBody("z".repeat(5000), MsgInOrigin.WAKE, "en", stt), firstId)
        assertEquals(stt, parts[0].stt)
        assertEquals("en", parts[0].langHint)
        assertTrue(parts.drop(1).all { it.stt == null && it.langHint == null })
        assertTrue(parts.all { it.origin == MsgInOrigin.WAKE })
    }

    @Test
    fun `a frame of 2049 bytes is refused by the codec, so a cut cannot slip back in unnoticed`() {
        val tooLong = Envelope(v = 1, id = firstId, ts = FRAME_TS, body = MsgInBody("a".repeat(2049), MsgInOrigin.PTT))
        assertTrue(encodeOutgoing(tooLong) is CodecResult.Refused)
    }
}
