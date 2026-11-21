// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The firmware byte caps of the notification fields (open-g2-hub `lib/protocol/limits.dart:35-40`: app id, title,
 * subtitle 63, message 511, display name 31), the code point cut with `…` inside the cap, and the clean before it.
 */
class NotificationTextTest {
    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

    /** A cut result is whole UTF-8: encoding and decoding it gives it back (no half code point, no U+FFFD). */
    private fun assertWhole(text: String) {
        assertEquals(text, String(text.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        assertTrue('\uFFFD' !in text)
    }

    @Test
    fun `the caps are the firmware's field buffers`() {
        assertEquals(
            listOf(63, 63, 511, 31, 63),
            listOf(
                NotificationText.TITLE_BYTES,
                NotificationText.SUBTITLE_BYTES,
                NotificationText.MESSAGE_BYTES,
                NotificationText.DISPLAY_NAME_BYTES,
                NotificationText.APP_ID_BYTES,
            ),
        )
    }

    @Test
    fun `a field within its cap is kept as it is, also at exactly the cap`() {
        assertEquals("Hello", NotificationText.fit("Hello", 63))
        val exact = "a".repeat(63)
        assertEquals(exact, NotificationText.fit(exact, 63))
        val cyrillic = "я".repeat(15) + "a" // 31 bytes
        assertEquals(cyrillic, NotificationText.fit(cyrillic, 31))
    }

    @Test
    fun `a field one byte over its cap is cut and ends in an ellipsis inside the cap`() {
        val cut = NotificationText.fit("a".repeat(64), 63)
        assertEquals("a".repeat(60) + "…", cut)
        assertEquals(63, bytes(cut))
    }

    @Test
    fun `the cut falls between code points for two, three and four byte characters`() {
        for ((text, cap) in listOf(
            "я".repeat(40) to 63,
            "€".repeat(30) to 63,
            "😀".repeat(20) to 63,
            "a" + "я".repeat(40) to 63,
        )) {
            val cut = NotificationText.fit(text, cap)
            assertTrue(bytes(cut) <= cap, "over the cap: ${bytes(cut)}")
            assertTrue(cut.endsWith("…"))
            assertTrue(text.startsWith(cut.removeSuffix("…")), "not a prefix of the text")
            assertWhole(cut)
        }
        assertEquals("a" + "я".repeat(29) + "…", NotificationText.fit("a" + "я".repeat(40), 63))
        assertEquals("😀".repeat(15) + "…", NotificationText.fit("😀".repeat(20), 63))
    }

    @Test
    fun `a long message is cut at 511 bytes and a long app label at 31`() {
        val message = NotificationText.fit("b".repeat(600), NotificationText.MESSAGE_BYTES)
        assertEquals("b".repeat(508) + "…", message)
        val label = NotificationText.fit("Приложение для заметок и задач", NotificationText.DISPLAY_NAME_BYTES)
        assertTrue(bytes(label) <= 31 && label.endsWith("…"))
        assertWhole(label)
    }

    @Test
    fun `C0 and C1 controls and DEL become spaces and a line feed stays`() {
        val text = "a\u0000b\tc\r\nd\u001Fe\u007Ff\u0085g\u009Fh"
        assertEquals("a b c \nd e f g h", NotificationText.clean(text))
    }

    @Test
    fun `bidi overrides, isolates and marks are dropped and other characters stay`() {
        val text = "\u202Aa\u202Bb\u202Cc\u202Dd\u202Ee\u2066f\u2067g\u2068h\u2069i\u200Ej\u200Fk\u061Cl\u200Bm"
        assertEquals("abcdefghijkl\u200Bm", NotificationText.clean(text))
    }

    @Test
    fun `the clean comes before the cut, so dropped characters cost no bytes`() {
        assertEquals("abc", NotificationText.fit("\u202E".repeat(63) + "abc", 63))
        assertEquals(" ".repeat(63), NotificationText.fit("\u0001".repeat(63), 63))
    }

    @Test
    fun `quotes, backslashes and slashes are text - kept, the JSON writer escapes them`() {
        val text = "\",\"action\":1,\"msg_id\":7,\"x\":\"\\/"
        assertEquals(text, NotificationText.fit(text, 63))
    }
}
