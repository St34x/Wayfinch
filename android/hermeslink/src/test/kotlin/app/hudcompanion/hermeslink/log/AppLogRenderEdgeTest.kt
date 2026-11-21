// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Edge behaviour of [AppLog.render]: look-alike separators and invisible characters after a listed word, the exact
 * boundary of the control-character rule, and what the runtime check does not look at (the tail of a listed line).
 */
class AppLogRenderEdgeTest {
    private val unlisted = AppLog.UNLISTED

    @Test
    fun `a look-alike separator or invisible character after a listed word renders unlisted`() {
        val lookAlikes =
            listOf(
                "enrol\u00a0failed", // no-break space: not the space the word ends at
                "enrol\u3000failed", // ideographic space
                "enrol\u200bfailed", // zero-width space
                "enrol\u2009failed", // thin space
                "enrol\ufeff",
                "\u200benrol failed",
                "\ufeffenrol failed",
                "\u00a0enrol failed",
                "\uff45nrol failed", // fullwidth e
                "enr\u043el failed", // Cyrillic o
                "enrol\u202e failed", // right-to-left override glued to the word
            )
        lookAlikes.forEach { assertEquals(unlisted, AppLog.render(it), "rendered through: <${it.escaped()}>") }
    }

    @Test
    fun `the first word ends at the first space only so a second space or a trailing space is tail`() {
        assertEquals("enrol  failed", AppLog.render("enrol  failed"))
        assertEquals("enrol ", AppLog.render("enrol "))
        assertEquals("link: ", AppLog.render("link: "))
        assertEquals(unlisted, AppLog.render(" "))
        assertEquals(unlisted, AppLog.render(" enrol"))
    }

    @Test
    fun `every C0 control character and no other makes a listed line unlisted`() {
        val rejected =
            (Char.MIN_VALUE..Char.MAX_VALUE)
                .filter { AppLog.render("enrol x${it}y") == unlisted }
                .map { it.code }
        assertEquals((0..0x1f).toList(), rejected)
        assertEquals("enrol x y", AppLog.render("enrol x y"), "U+0020 is the first char that passes")
    }

    @Test
    fun `a control character after every listed word renders unlisted, also as the only tail`() {
        AppLog.WORDS.forEach { word ->
            (0..0x1f).forEach { code ->
                val c = code.toChar()
                assertEquals(unlisted, AppLog.render("$word$c"), "$word + U+%04X".format(code))
                assertEquals(unlisted, AppLog.render("$word x$c"), "$word x + U+%04X".format(code))
            }
        }
    }

    /** Known gap (REV/SEC T1.338): DEL, C1, NEL and the Unicode line separators pass; Logcat splits on `\n` only. */
    @Test
    fun `known gap - DEL, C1 controls and the Unicode line separators pass through a listed line`() {
        val passing =
            listOf(
                "enrol x\u007fy",
                "enrol x\u0080y",
                "enrol x\u0085y", // NEL
                "enrol x\u009fy",
                "enrol x\u2028y", // line separator
                "enrol x\u2029y", // paragraph separator
            )
        passing.forEach { assertEquals(it, AppLog.render(it), "now rendered: <${it.escaped()}>") }
    }

    /** The runtime check is the first word and one-line only; that a tail holds no secret is the pin's job. */
    @Test
    fun `the tail of a listed line is not inspected at run time`() {
        val tails =
            listOf(
                "token eyJhbGciOiJIUzI1NiJ9.payload.signature",
                "enrol host=hermes.example.com otp=ABCDEFGHJKLMNPQRSTUVWX",
                "identity error=a message with spaces",
                "link: \u00e9\u00e8 \ud83d\ude00",
            )
        tails.forEach { assertEquals(it, AppLog.render(it)) }
    }

    @Test
    fun `a very long listed line is passed whole and a long unlisted one is unlisted`() {
        val body = "x".repeat(LONG)
        assertEquals("enrol $body", AppLog.render("enrol $body"))
        assertEquals(unlisted, AppLog.render("$body enrol"))
        assertEquals(unlisted, AppLog.render(body))
    }

    @Test
    fun `render gives the same answer for its own output`() {
        val samples = listOf("enrol failed", "enrol\nfailed", "", "link: welcome", "nope", "token\u0001")
        samples.forEach { assertEquals(AppLog.render(it), AppLog.render(AppLog.render(it)), it.escaped()) }
        assertTrue(AppLog.UNLISTED !in AppLog.WORDS, "the replacement text must not itself be a listed word")
    }

    private fun String.escaped(): String =
        map { if (it < ' ' || it.code > 0x7e) "\\u%04x".format(it.code) else it.toString() }.joinToString("")

    private companion object {
        const val LONG = 20_000
    }
}
