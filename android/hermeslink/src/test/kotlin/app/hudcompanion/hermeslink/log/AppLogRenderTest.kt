// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T1.338 word table: [AppLog.render] lets a line through only when its first word is listed and it is one line. */
class AppLogRenderTest {
    private val words =
        listOf(
            "enrol",
            "enrol_answer",
            "enrol_marker",
            "enrol_no_answer",
            "enrol_prepare",
            "enrol_result",
            "enrol_send",
            "enrol_sign",
            "enrol_startup",
            "enrol_store",
            "token",
            "trust",
            "identity",
            "revoke",
            "link:",
            "link",
        )

    @Test
    fun `the table holds exactly the 16 decided words`() {
        assertEquals(16, words.size)
        assertEquals(words.toSet(), AppLog.WORDS)
    }

    @Test
    fun `each listed word with a fixed tail renders unchanged`() {
        words.forEach { word ->
            val line = "$word step=2 error=java.io.IOException"
            assertEquals(line, AppLog.render(line), word)
            assertEquals(word, AppLog.render(word), "$word alone")
        }
    }

    @Test
    fun `an unlisted or bent first word renders unlisted`() {
        val bent =
            listOf(
                "enrolX failed",
                "enrolX",
                "link:x closed",
                "Link: closed 1000",
                "ENROL failed",
                "enrol_debug token=abc",
                " enrol failed",
                "\tenrol failed",
                "",
                " ",
                "unlisted",
                "https://hermes.example.com/enroll",
            )
        bent.forEach { assertEquals(AppLog.UNLISTED, AppLog.render(it), "rendered through: <$it>") }
    }

    @Test
    fun `a line with a control character renders unlisted`() {
        val forged =
            listOf(
                "enrol failed\nI HudLink: token abc",
                "enrol failed\r",
                "link: closed 1000\u0000",
                "identity install error=x\u001b[2J",
                "revoke run=1\tfailed=0",
            )
        forged.forEach { assertEquals(AppLog.UNLISTED, AppLog.render(it), "rendered through: <$it>") }
        assertEquals("trust load invalid error=x\u0020y", AppLog.render("trust load invalid error=x y"))
    }

    @Test
    fun `the tag is the one fixed tag`() {
        assertEquals("HudLink", AppLog.TAG)
        assertEquals("unlisted", AppLog.UNLISTED)
    }
}
