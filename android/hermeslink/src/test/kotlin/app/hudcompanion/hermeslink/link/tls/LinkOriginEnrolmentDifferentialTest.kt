// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The origin rule of [LinkUrl] is a copy of the enrolment rule (`HttpsOrigin` is internal to `:protocol`). This feeds
 * the same `url` strings to the real enrolment parser and to [LinkUrl.derive]: every `url` enrolment accepts derives
 * to the `wss://` form of the origin enrolment stores, and every `url` enrolment refuses derives to null.
 */
class LinkOriginEnrolmentDifferentialTest {
    private fun enrol(url: String): EnrolmentPayload {
        val json = """{"version":1,"url":${quote(url)},"code":"${"A".repeat(CODE)}","pins":["sha256/$PIN"]}"""
        return EnrolmentPayload.parse(json)
    }

    private fun quote(text: String): String =
        buildString {
            append('"')
            text.forEach { c ->
                when {
                    c == '"' || c == '\\' -> append('\\').append(c)
                    c.code < SPACE || c.code > ASCII_MAX -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
            append('"')
        }

    private fun expectedLink(origin: String): String {
        val authority = origin.removePrefix("https://").lowercase().removeSuffix(":443")
        return "wss://$authority/ws"
    }

    /** Returns true when enrolment accepted [url]; asserts that [LinkUrl] agrees either way. */
    private fun agree(url: String): Boolean {
        val parsed = enrol(url)
        if (parsed is EnrolmentPayload.Parsed) {
            assertEquals(expectedLink(parsed.origin), LinkUrl.derive(parsed.origin), "stored origin of $url")
            assertEquals(expectedLink(parsed.origin), LinkUrl.derive(url), "raw url $url")
            return true
        }
        assertNull(LinkUrl.derive(url), "enrolment refuses ${quote(url)} ($parsed)")
        return false
    }

    /** Each `https://<tail>` in [accepted] must be accepted by enrolment, each in [refused] refused; both agree. */
    private fun check(
        accepted: List<String>,
        refused: List<String>,
    ) {
        accepted.forEach { assertTrue(agree("https://$it"), "accepted: $it") }
        refused.forEach { assertTrue(!agree("https://$it"), "refused: $it") }
    }

    @Test
    fun `numeric and dotted hosts - the same hosts pass and fail in both parsers`() {
        check(
            accepted = listOf("1.2.3.4", "0.0.0.0", "255.255.255.255", "a.1b", "1.2.3.4a"),
            refused =
                listOf("127.1", "0177.0.0.1", "1.2.3.4.", "h.", "a..b", "-a.b", "a-.b", "1.2.3.256", "01.2.3.4") +
                    listOf("1.2.3", "1.2.3.4.5", "0x7f.0.0.1", "0X7F.1", "2130706433", "a.0x", "a.0xg", ".a", ".") +
                    listOf("a._b", "h_x"),
        )
    }

    @Test
    fun `case, punycode and length limits agree`() {
        val longest = listOf("a".repeat(LABEL), "b".repeat(LABEL), "c".repeat(LABEL), "d".repeat(LABEL - 2))
        val host = longest.joinToString(".")
        assertEquals(HOST_MAX, host.length, "fixture: the longest host")
        check(
            accepted =
                listOf("H.EXAMPLE.COM", "Example.Com:8443", "xn--bcher-kva.example", "XN--BCHER-KVA.EXAMPLE") +
                    listOf("a-b-c.d", host, "a".repeat(LABEL) + ".com", "0a", "a0", "a--b"),
            refused =
                listOf("${host}x", "a".repeat(LABEL + 1) + ".com", "b\u00fccher.example", "\u212Aelvin.example") +
                    listOf("\uff48.example", "h\u0130.example", "h .com", "h\t", "h\n", "", "h%41", "h;", "h,i"),
        )
        assertEquals("wss://h.example.com/ws", LinkUrl.derive("https://H.EXAMPLE.com"))
    }

    @Test
    fun `ports agree - zero, 65536, a leading zero, a plus sign, non-ASCII digits, an empty port`() {
        check(
            accepted = listOf("h:1", "h:80", "h:443", "h:65535", "h:8443", "h:4430", "h:10000"),
            refused =
                listOf("h:0", "h:00", "h:65536", "h:99999", "h:100000", "h:08443", "h:0443", "h:+80", "h:-1") +
                    listOf("h:8 0", "h:", "h:\u0668\u0660", "h:0x50", "h:1e2", "h:80.0", "h:80:90", "h:443:443") +
                    listOf(":443", ":", "h:443/x", "h:443?q"),
        )
        assertEquals("wss://h/ws", LinkUrl.derive("https://h:443"), "443 is left out of the link URL")
        assertEquals("wss://h:4430/ws", LinkUrl.derive("https://h:4430"))
    }

    @Test
    fun `user info, IPv6 literals and everything after the authority agree`() {
        check(
            accepted = listOf("h", "h/", "h:8443/"),
            refused =
                listOf("@h", ":@h", "u@h", "u:p@h", "h@h2", "h:443@h2", "[::1]", "[::1]:443", "::1") +
                    listOf("[2001:db8::1]:8443", "[::ffff:1.2.3.4]", "h//", "h/x", "h/ ", "h?", "h#", "h/?") +
                    listOf("h/#x", "h\\", ""),
        )
        assertNotNull(LinkUrl.derive("https://h/"))
    }

    @Test
    fun `schemes agree - only a lower-case https origin passes`() {
        listOf("http://h", "HTTPS://h", "Https://h", "https:/h", "https:h", "https:///", "wss://h", "h", "").forEach {
            assertTrue(!agree(it), "refused: $it")
        }
    }

    @Test
    fun `parity with LinkHardeningTest - its refused rows and its controls get the same answer from enrolment`() {
        check(
            accepted = listOf("127.0.0.1:8443", "h-1.example.com:443", "H.Example.COM:8443", "H.EXAMPLE.com/"),
            refused =
                listOf("h%2Eexample.com", "h ", "h\n", "2130706433", "127.1", "0x7f.1", "0177.0.0.1", "h.") +
                    listOf("127.0.0.1.", "@h", ":@h", "h:", "h:0443", "h\\"),
        )
    }

    @Test
    fun `control - the differential does not pass vacuously`() {
        val parsed = enrol("https://Host.Example:8443/")
        assertTrue(parsed is EnrolmentPayload.Parsed, "enrolment accepts a plain origin: $parsed")
        assertTrue(enrol("https://127.1") is EnrolmentPayload.Refused, "enrolment refuses a short IPv4 form")
    }

    private companion object {
        const val CODE = 22
        const val LABEL = 63
        const val HOST_MAX = 253
        const val SPACE = 0x20
        const val ASCII_MAX = 0x7e
        const val PIN_CHARS = 43
        val PIN = "A".repeat(PIN_CHARS) + "="
    }
}
