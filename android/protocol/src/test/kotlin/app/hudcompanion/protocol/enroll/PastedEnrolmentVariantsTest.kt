// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.enroll

import app.hudcompanion.protocol.enroll.Payloads.json
import app.hudcompanion.protocol.enroll.Payloads.link
import app.hudcompanion.protocol.enroll.Payloads.withUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively as withinTime

/** Pasted text as chat apps give it: emoji, direction marks, CRLF, punctuation, invisible characters, size bounds. */
class PastedEnrolmentVariantsTest {
    private val good = link(json())
    private val want = EnrolmentPayload.parse(good)

    private fun read(text: String) = PastedEnrolment.read(text)

    private fun parsed(text: String): EnrolmentPayload.Parsed? =
        ((read(text) as? PastedEnrolment.Pasted.Read)?.payload as? EnrolmentPayload.Parsed)

    private fun refused(text: String): PasteRefusal? = (read(text) as? PastedEnrolment.Pasted.Refused)?.reason

    private fun parserRefusal(text: String): EnrolmentRefusal? =
        ((read(text) as? PastedEnrolment.Pasted.Read)?.payload as? EnrolmentPayload.Refused)?.reason

    @Test
    fun `a long chat message with emoji and a flag around the link is read`() {
        val chat =
            "🛡️ Root side · 14:02\n👩\u200D💻 Enrol your phone 🇫🇷🇩🇪 (one use):\n$good\n" +
                "⏳ expires in 10 min 😀😀😀 " + "lorem ipsum ".repeat(300)
        assertEquals(want, parsed(chat))
    }

    @Test
    fun `direction marks and embeddings around and inside the link are dropped`() {
        val rtl = "\u200F\u202E\u2067\u061C"
        assertEquals(want, parsed("שלום $rtl$good\u202C\u2069\u200E"))
        val inside = good.substring(0, 25) + "\u200F\u202A" + good.substring(25)
        assertEquals(want, parsed(inside))
    }

    @Test
    fun `carriage return line feed and a lone carriage return around the link`() {
        assertEquals(want, parsed("Hi\r\n$good\r\nBye\r\n"))
        assertEquals(want, parsed("Hi\r$good\rBye"))
    }

    @Test
    fun `the same link twice, also with different invisible characters, is one link`() {
        assertEquals(want, parsed("$good\r\n$good"))
        assertEquals(want, parsed("$good\n\u200B$good\u00AD"))
        assertEquals(want, parsed(good + "\n" + good.substring(0, 22) + "\u200D" + good.substring(22)))
    }

    @Test
    fun `a second link with another fragment is refused whatever surrounds it`() {
        val other = link(withUrl("https://other.example.com"))
        assertEquals(PasteRefusal.TWO_LINKS, refused("old: $other\nnew: $good"))
        assertEquals(PasteRefusal.TWO_LINKS, refused("$good\u200B\n\u00A0$other\u200B"))
        assertEquals(PasteRefusal.TWO_LINKS, refused("$good\n$other\n$good"))
    }

    @Test
    fun `punctuation after the link is not part of it`() {
        for (tail in listOf(")", ".", ",", "!", "?", ">", "\"", "'", "”", "»", "]", "}", ";", ":", "…", "。", "😀")) {
            assertEquals(want, parsed("see ($good$tail"), "tail '$tail'")
        }
        assertEquals(want, parsed("(link: $good)."))
    }

    @Test
    fun `a dash or underscore stuck to the link is read as part of it and refused by the parser`() {
        assertNotNull(parserRefusal("$good-"), "dash")
        assertNotNull(parserRefusal("${good}_"), "underscore")
        assertEquals(want, parsed("$good\u2014 em dash separates"))
    }

    @Test
    fun `soft hyphen and joiners inside the fragment do not split it`() {
        val at = good.length / 2
        for (invisible in listOf("\u00AD", "\u200D", "\u200C", "\u2060", "\uFEFF", "\u200B", "\u200E")) {
            val split = good.substring(0, at) + invisible + good.substring(at)
            assertEquals(want, parsed("x $split y"), "U+" + invisible.codePointAt(0).toString(16))
        }
    }

    @Test
    fun `a visible separator inside the fragment cuts the link and is refused`() {
        val at = good.length / 2
        for (sep in listOf(" ", "\u00A0", "\n", "\u2028", "\t", "\u202F", "\u3000")) {
            val split = good.substring(0, at) + sep + good.substring(at)
            val result = read(split)
            assertTrue(parsed(split) == null, "separator U+" + sep.codePointAt(0).toString(16) + " gives $result")
        }
    }

    @Test
    fun `an invisible character stuck between the link and a word merges them and the parser refuses`() {
        assertNotNull(parserRefusal("$good\u200Bthanks"))
        assertEquals(want, parsed("$good\u200B thanks"))
    }

    @Test
    fun `an upper case or mixed case scheme or host is no link`() {
        assertEquals(PasteRefusal.NO_LINK, refused(good.uppercase()))
        assertEquals(PasteRefusal.NO_LINK, refused("W" + good.substring(1)))
        assertEquals(PasteRefusal.NO_LINK, refused(good.replace("enroll", "Enroll")))
    }

    @Test
    fun `a query form or a path form is no link`() {
        val fragment = good.substringAfter('#')
        assertEquals(PasteRefusal.NO_LINK, refused("wayfinch://enroll?x=$fragment"))
        assertEquals(PasteRefusal.NO_LINK, refused("wayfinch://enroll/#$fragment"))
        assertEquals(PasteRefusal.NO_LINK, refused("https://example.com/#$fragment"))
        assertEquals(PasteRefusal.NO_LINK, refused("wayfinch:enroll#$fragment"))
    }

    @Test
    fun `the 16 KiB bound is inclusive and counts the text before invisible characters are dropped`() {
        val max = PastedEnrolment.MAX_CHARS
        val atBound = good + " ".repeat(max - good.length)
        assertEquals(max, atBound.length)
        assertEquals(want, parsed(atBound))
        assertEquals(PasteRefusal.TOO_LARGE, refused(atBound + " "))
        assertEquals(PasteRefusal.TOO_LARGE, refused(good + "\u200B".repeat(max)))
        assertEquals(want, parsed("\u200B".repeat(max - good.length) + good))
    }

    @Test
    fun `a link in the last characters of a text at the bound is found`() {
        val max = PastedEnrolment.MAX_CHARS
        val text = "x".repeat(max - good.length - 1) + " " + good
        assertEquals(max, text.length)
        assertEquals(want, parsed(text))
    }

    @Test
    fun `a link whose payload is above the parser bound is refused with the parser reason`() {
        val big = link(json(code = "\"" + "A".repeat(PastedEnrolment.MAX_CHARS / 4) + "\""))
        assertNotNull(parserRefusal(big))
    }

    @Test
    fun `hostile texts finish fast and never throw`() {
        val max = PastedEnrolment.MAX_CHARS
        val prefix = "wayfinch://enroll#"
        val texts =
            listOf(
                prefix.repeat(max / prefix.length),
                prefix + "A".repeat(max - prefix.length),
                "wayfinch://enroll".repeat(max / 17),
                "\uD83D".repeat(max),
                "\u0000".repeat(max),
                "{".repeat(max),
                "-".repeat(max),
                "$good\uD83D",
            )
        for (text in texts) {
            withinTime(Duration.ofSeconds(2)) { read(text) }
        }
        assertEquals(PasteRefusal.NO_LINK, refused("\uD83D"))
        assertNull(parsed("{".repeat(max)))
    }

    @Test
    fun `bare JSON is read only when it is the whole text`() {
        assertEquals(EnrolmentPayload.parse(json()), parsed("\u200B\u00A0 ${json()} \u00A0\u200B"))
        assertEquals(PasteRefusal.NO_LINK, refused("code: ${json()}"))
        assertEquals(PasteRefusal.NO_LINK, refused("😀 ${json()}"))
        assertEquals(want, parsed("${json()}\n$good"))
    }
}
