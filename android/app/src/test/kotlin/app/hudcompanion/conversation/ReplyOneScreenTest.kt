// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The agent-reply notification carries only the start of the reply that fits one glasses pop-up screen (a reply of up
 * to 511 bytes made the firmware draw a scroll mark that no gesture can use). The size is in characters
 * and a setting; the text of the chat is never touched. [ReplyNotifier] builds a platform notification that a JVM test
 * cannot post, so its wiring is pinned by a source test.
 */
class ReplyOneScreenTest {
    private val long =
        "The build is green and the release candidate passed every check, so the next step is the signing " +
            "of the package, after that the upload and then the long wait for the store review to finish."

    @Test
    fun `a long reply is cut to its start on a word boundary and closed with an ellipsis`() {
        val cut = ReplyOneScreen.cut(long, 60)
        assertTrue(cut.length <= 60, "at most the size: ${cut.length}")
        assertTrue(cut.endsWith("…"), cut)
        val kept = cut.removeSuffix("…")
        assertTrue(long.startsWith(kept), "a start of the reply: $cut")
        assertTrue(long[kept.length] == ' ', "the cut falls on a space, not inside a word: $cut")
        assertEquals("The build is green and the release candidate passed every…", cut)
    }

    @Test
    fun `a reply that fits the size is unchanged`() {
        assertEquals("the build is green", ReplyOneScreen.cut("the build is green", 150))
        assertEquals(long.take(60), ReplyOneScreen.cut(long.take(60), 60), "exactly the size fits")
        assertEquals("", ReplyOneScreen.cut("", 60))
    }

    @Test
    fun `size 0 is no cut`() {
        assertEquals(long, ReplyOneScreen.cut(long, 0))
    }

    @Test
    fun `the size changes the cut`() {
        val small = ReplyOneScreen.cut(long, 40)
        val large = ReplyOneScreen.cut(long, 120)
        assertTrue(small.length <= 40 && large.length <= 120)
        assertTrue(small.length < large.length, "${small.length} < ${large.length}")
        assertTrue(large.removeSuffix("…").startsWith(small.removeSuffix("…")), "the larger start extends the smaller")
    }

    @Test
    fun `a text with no space in the window is cut at the size and a pair of code units is never split`() {
        val word = "x".repeat(200)
        assertEquals("x".repeat(49) + "…", ReplyOneScreen.cut(word, 50))
        val emoji = "😀".repeat(40)
        val cut = ReplyOneScreen.cut(emoji, 11)
        assertEquals("😀".repeat(10) + "…", cut)
        assertTrue(cut.codePointCount(0, cut.length) <= 11)
    }

    @Test
    fun `a Cyrillic reply is cut by characters, not by bytes`() {
        val text = "Сборка зелёная, кандидат прошёл все проверки, дальше подпись пакета и загрузка в магазин."
        val cut = ReplyOneScreen.cut(text, 40)
        assertTrue(cut.codePointCount(0, cut.length) <= 40, cut)
        assertTrue(cut.endsWith("…") && cut.length > 30, "most of the 40 characters are used: $cut")
    }

    @Test
    fun `the notifier cuts the notification text with the setting and leaves the stored message alone`() {
        val source = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/conversation/ReplyNotifier.kt").readText()
        val cutCall = Regex("""setContentText\(\s*ReplyOneScreen\.cut\(message\.text,\s*limit\(\)\)\s*\)""")
        assertTrue(
            cutCall.containsMatchIn(source),
            "the notification text is the cut start, sized by the setting read at every post",
        )
        assertTrue("SettingKeys.NOTIFICATION_REPLY_SCREEN_CHARS" in source, "the size is the setting")
        val rewrite = Regex("""message\.copy\(|\.text\s*=""")
        assertTrue(rewrite.containsMatchIn(source).not(), "the message is never rewritten")
    }
}
