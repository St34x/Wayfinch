// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

/**
 * Differential: what `EnrolmentPayload.parse` refuses, a hand-built `Parsed` must not be sent either (the KDoc of
 * `send` and `unsendable` says the rules are the parser's). Each test first proves the parser refuses the input.
 */
class EnrolClientParserParityTest {
    private val pin = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { SEVEN })

    private fun link(
        url: String,
        pins: List<String>,
    ): String {
        val list = pins.joinToString(",") { "\"$it\"" }
        val json = """{"version":1,"url":"$url","code":"AAAAAAAAAAAAAAAAAAAAAA","pins":[$list]}"""
        return "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun handBuilt(
        origin: String,
        pins: List<String>,
    ): EnrolmentPayload.Parsed = EnrolmentPayload.Parsed(origin, originHost(origin), "AAAAAAAAAAAAAAAAAAAAAA", pins)

    @Test
    fun `a hand-built origin with user info, a path, a query, a fragment or a non-ASCII host is not sendable`() {
        val origins =
            listOf(
                "https://user:pw@enrol.example",
                "https://enrol.example/path",
                "https://enrol.example?x=1",
                "https://enrol.example#f",
                "https://b\u00fccher.example",
                "HTTPS://enrol.example",
                "https://enrol.example:08443",
                "https://0x7f.1",
            )
        origins.forEach {
            val parsed = EnrolmentPayload.parse(link(it, listOf(pin)))
            assertTrue(parsed is EnrolmentPayload.Refused, "premise: the parser refuses <$it>")
        }
        val sendable = origins.filter { unsendable(handBuilt(it, listOf(pin))) == null }
        assertEquals(emptyList<String>(), sendable, "origins the parser refuses but send would post to")
    }

    @Test
    fun `a hand-built list with a repeated pin is not sendable`() {
        val pins = listOf(pin, pin)
        val parsed = EnrolmentPayload.parse(link("https://enrol.example", pins))
        assertTrue(parsed is EnrolmentPayload.Refused, "premise: the parser refuses a repeated pin")
        assertEquals("BAD_PINS", unsendable(handBuilt("https://enrol.example", pins)))
    }

    private companion object {
        const val PIN_BYTES = 32
        const val SEVEN: Byte = 7
    }
}
