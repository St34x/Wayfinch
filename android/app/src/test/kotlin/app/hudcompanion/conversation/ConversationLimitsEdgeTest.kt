// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LinkStatus
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** No length limit on a question (T1.454) and no count limit where the list used to cut, through the controller. */
class ConversationLimitsEdgeTest {
    private val up = ConversationState(link = LinkStatus(connected = true))
    private val rig = ConversationRig()

    @AfterEach
    fun close() = rig.close()

    /** [fill] repeated up to [bytes] UTF-8 bytes, padded with ASCII where the width does not divide evenly. */
    private fun textOf(
        bytes: Int,
        fill: String,
    ): String {
        val width = fill.toByteArray(Charsets.UTF_8).size
        val text = fill.repeat(bytes / width) + "a".repeat(bytes % width)
        check(text.toByteArray(Charsets.UTF_8).size == bytes) { "fixture is not $bytes bytes" }
        return text
    }

    @Test
    fun `a question of any length may go out, for one to four byte characters`() {
        listOf("a", "\u00e9", "\u20ac", "\uD83D\uDE00").forEach { fill ->
            listOf(1999, 2000, 2001, 2049, 10_000, 200_000).forEach { bytes ->
                assertTrue(up.canSend(textOf(bytes, fill), true), "$bytes bytes of '$fill'")
            }
        }
    }

    @Test
    fun `an unpaired surrogate never throws, whatever the length`() {
        // the call itself is the assertion: a throw fails the test
        listOf("\uD83D", "\uDE00", "\uDE00\uD83D", "a\uD83D", "\uD83D".repeat(LONG)).forEach {
            up.canSend(it, true)
        }
    }

    @Test
    fun `a text of 10 000 and of 200 000 bytes goes to the link whole and is listed whole`() {
        rig.up()
        listOf(textOf(10_000, "\u20ac"), textOf(200_000, "\uD83D\uDE00")).forEach { long ->
            assertTrue(rig.controller.send(long, available = true, via = rig.link))
            assertEquals(long, rig.link.sent.last(), "the text left unchanged, not cut")
            assertEquals(ConversationEntry(long, true), rig.entries.last())
        }
    }

    @Test
    fun `50 questions are all listed and the 51st drops nothing`() {
        rig.up()
        (1..EARLIER_LIMIT).forEach { assertTrue(rig.controller.send("q$it", true, rig.link)) }
        assertEquals((1..EARLIER_LIMIT).map { ConversationEntry("q$it", true) }, rig.entries)
        assertTrue(rig.controller.send("q51", true, rig.link))
        assertEquals((1..EARLIER_LIMIT + 1).map { ConversationEntry("q$it", true) }, rig.entries)
    }

    @Test
    fun `49 questions and one answer make 50 entries, and the next question keeps the oldest`() {
        rig.up()
        (1 until EARLIER_LIMIT).forEach { assertTrue(rig.controller.send("q$it", true, rig.link)) }
        rig.link.answer("a")
        rig.await("the answer is listed") { rig.entries.size == EARLIER_LIMIT }
        assertEquals("q1", rig.entries.first().text)
        assertEquals(ConversationEntry("a", false), rig.entries.last())
        assertTrue(rig.controller.send("next", true, rig.link))
        assertEquals(EARLIER_LIMIT + 1, rig.entries.size)
        assertEquals("q1", rig.entries.first().text)
        assertEquals(ConversationEntry("next", true), rig.entries.last())
    }

    @Test
    fun `answers alone are all listed the same way`() {
        rig.up()
        val last = "a${EARLIER_LIMIT + 1}"
        (1..EARLIER_LIMIT + 1).forEach { rig.link.answer("a$it") }
        rig.await("the last answer is listed") { rig.entries.lastOrNull()?.text == last }
        assertEquals((1..EARLIER_LIMIT + 1).map { ConversationEntry("a$it", false) }, rig.entries)
        assertEquals(EARLIER_LIMIT + 1, rig.answers.size, "the owner heard of every answer")
    }

    private companion object {
        const val LONG = 100_001
        const val EARLIER_LIMIT = 50 // the count the list used to keep (removed: no limit he asked for)
    }
}
