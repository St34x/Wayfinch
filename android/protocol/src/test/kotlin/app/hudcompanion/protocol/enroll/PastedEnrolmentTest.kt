// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.enroll

import app.hudcompanion.protocol.enroll.Payloads.json
import app.hudcompanion.protocol.enroll.Payloads.link
import app.hudcompanion.protocol.enroll.Payloads.withUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** M45: the one enrolment link taken out of a pasted chat message; the parser behind it stays strict. */
class PastedEnrolmentTest {
    private val good = link(json())
    private val other = link(withUrl("https://other.example.com"))

    private fun read(text: String) = PastedEnrolment.read(text)

    private fun parsed(text: String): EnrolmentPayload.Parsed? =
        ((read(text) as? PastedEnrolment.Pasted.Read)?.payload as? EnrolmentPayload.Parsed)

    private fun refused(text: String): PasteRefusal? = (read(text) as? PastedEnrolment.Pasted.Refused)?.reason

    @Test
    fun `the link alone is read as the parser reads it`() {
        assertEquals(EnrolmentPayload.parse(good), parsed(good))
        assertEquals("glasses.example.com", parsed(good)?.host)
    }

    @Test
    fun `a link inside a multi line chat message is found`() {
        val message = "Root side: enrol your phone\nOpen this link on the phone:\n$good\nIt works once."
        assertEquals(EnrolmentPayload.parse(good), parsed(message))
    }

    @Test
    fun `no break spaces and zero width characters around the link are dropped`() {
        val zw = "\u200B\uFEFF\u2060\u200E"
        assertEquals(EnrolmentPayload.parse(good), parsed("\u00A0$zw$good$zw\u00A0\u202F\n"))
        assertEquals(EnrolmentPayload.parse(good), parsed("Link:\u00A0$good\u200B"))
    }

    @Test
    fun `a zero width character inside the link does not split it`() {
        val split = good.substring(0, 30) + "\u200B" + good.substring(30)
        assertEquals(EnrolmentPayload.parse(good), parsed(split))
    }

    @Test
    fun `two different links are refused`() {
        assertEquals(PasteRefusal.TWO_LINKS, refused("$good\n$other"))
    }

    @Test
    fun `the same link twice is read once`() {
        assertEquals(EnrolmentPayload.parse(good), parsed("$good\n\nagain: $good"))
    }

    @Test
    fun `text without a link is refused`() {
        assertEquals(PasteRefusal.NO_LINK, refused("hello, here is nothing"))
        assertEquals(PasteRefusal.NO_LINK, refused(""))
        assertEquals(PasteRefusal.NO_LINK, refused("wayfinch://enroll#"))
    }

    @Test
    fun `the bare JSON with spaces around it still reads`() {
        assertEquals(EnrolmentPayload.parse(json()), parsed("\u00A0 ${json()}\n"))
    }

    @Test
    fun `a broken link is refused by the strict parser with its reason`() {
        val broken = link("{\"version\":2}")
        val result = read("text $broken")
        assertTrue(result is PastedEnrolment.Pasted.Read)
        assertTrue((result as PastedEnrolment.Pasted.Read).payload is EnrolmentPayload.Refused)
    }

    @Test
    fun `the screen gets the payload or only the refusal name`() {
        assertEquals(EnrolmentPayload.parse(good) to "", PastedEnrolment.parsedOrReason("x\n$good"))
        assertEquals(null to "TWO_LINKS", PastedEnrolment.parsedOrReason("$good $other"))
        assertEquals(null to "BAD_VERSION", PastedEnrolment.parsedOrReason(link(json(version = "2"))))
    }

    @Test
    fun `text above the bound is refused before any search`() {
        assertEquals(PasteRefusal.TOO_LARGE, refused(good + " ".repeat(PastedEnrolment.MAX_CHARS)))
    }
}
