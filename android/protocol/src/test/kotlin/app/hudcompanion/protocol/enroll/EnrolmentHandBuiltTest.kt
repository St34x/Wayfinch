// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * `EnrolmentPayload.originAndPinsRefusal` (SEC N-a, used by the enrol client's `send`): for a hand-built `Parsed` it
 * gives the reason [EnrolmentPayload.parse] gives for the same url or pins, and null for every parser output.
 */
class EnrolmentHandBuiltTest {
    private fun handBuilt(
        origin: String = Payloads.ORIGIN,
        pins: List<String> = Payloads.pins,
    ) = EnrolmentPayload.Parsed(origin, origin.substringAfter("://").substringBefore(':'), Payloads.CODE, pins)

    private fun parsedReason(json: String): EnrolmentRefusal? =
        (EnrolmentPayload.parse(json) as? EnrolmentPayload.Refused)?.reason

    private fun pinsJson(pins: List<String>): String =
        Payloads.json(pins = pins.joinToString(",", "[", "]") { "\"$it\"" })

    @Test
    fun `an origin gets the parser's own reason, and a parser output passes`() {
        val urls =
            listOf(
                "https://glasses.example.com",
                "https://glasses.example.com:8443",
                "https://GLASSES.Example.com",
                "https://xn--bcher-kva.example",
                "https://192.0.2.7:1",
                "http://glasses.example.com",
                "HTTPS://glasses.example.com",
                "https://user:pw@glasses.example.com",
                "https://glasses.example.com/x",
                "https://glasses.example.com?x=1",
                "https://glasses.example.com#f",
                "https://glasses.example.com:08443",
                "https://glasses.example.com:65536",
                "https://b\u00fccher.example",
                "https://0x7f.1",
                "https://127.1",
                "https://2130706433",
                "https://[::1]",
                "https://",
                "https:",
                " https://glasses.example.com",
                "",
            )
        val refusals = urls.map { parsedReason(Payloads.withUrl(it)) }
        assertEquals(VALID_URLS, refusals.count { it == null }, "premise: the first five parse")
        assertEquals(refusals, urls.map { EnrolmentPayload.originAndPinsRefusal(handBuilt(origin = it)) })
        val parses = urls.map { EnrolmentPayload.parse(Payloads.withUrl(it)) }
        val parsed = parses.filterIsInstance<EnrolmentPayload.Parsed>()
        assertEquals(VALID_URLS, parsed.size)
        parsed.forEach { assertNull(EnrolmentPayload.originAndPinsRefusal(it), it.origin) }
    }

    @Test
    fun `an origin the parser reads as another origin (a trailing slash) is BAD_URL`() {
        val parsed = EnrolmentPayload.parse(Payloads.withUrl(Payloads.ORIGIN + "/")) as EnrolmentPayload.Parsed
        assertEquals(Payloads.ORIGIN, parsed.origin, "premise: the parser drops the slash")
        assertNull(EnrolmentPayload.originAndPinsRefusal(parsed))
        assertEquals(EnrolmentRefusal.BAD_URL, EnrolmentPayload.originAndPinsRefusal(handBuilt(Payloads.ORIGIN + "/")))
    }

    @Test
    fun `a host that is not the origin's host as written is BAD_HOST`() {
        val other = handBuilt().copy(host = "evil.example")
        assertEquals(EnrolmentRefusal.BAD_HOST, EnrolmentPayload.originAndPinsRefusal(other))
        val recased = handBuilt("https://GLASSES.Example.com").copy(host = "glasses.example.com")
        assertEquals(EnrolmentRefusal.BAD_HOST, EnrolmentPayload.originAndPinsRefusal(recased), "exact equality")
        assertNull(EnrolmentPayload.originAndPinsRefusal(handBuilt("https://GLASSES.Example.com:8443")))
    }

    @Test
    fun `a repeated pin is BAD_PINS, as in the parser`() {
        val twice = listOf(Payloads.pin(1), Payloads.pin(1))
        assertEquals(EnrolmentRefusal.BAD_PINS, parsedReason(pinsJson(twice)), "premise")
        assertEquals(EnrolmentRefusal.BAD_PINS, EnrolmentPayload.originAndPinsRefusal(handBuilt(pins = twice)))
    }

    @Test
    fun `a pin list gets the parser's own reason`() {
        val nine = (1..NINE).map(Payloads::pin)
        val lists =
            listOf(
                Payloads.pins,
                nine.dropLast(1),
                nine,
                emptyList(),
                listOf("sha1/" + "A".repeat(SHA1_CHARS) + "="),
                listOf(Payloads.pin(1).dropLast(1)),
                listOf(Payloads.pin(1).replaceFirst("sha256/", "SHA256/")),
                listOf(Payloads.pin(1) + " "),
            )
        val refusals = lists.map { parsedReason(pinsJson(it)) }
        assertEquals(listOf(null, null), refusals.take(2), "premise: two and eight pins parse")
        assertEquals(refusals, lists.map { EnrolmentPayload.originAndPinsRefusal(handBuilt(pins = it)) })
    }

    @Test
    fun `a pin list emptied at its size read gives BAD_PINS and does not throw`() {
        val pins = EmptiedOnSize(Payloads.pin(1))
        val result = runCatching { EnrolmentPayload.originAndPinsRefusal(handBuilt(pins = pins)) }
        assertNull(result.exceptionOrNull(), "originAndPinsRefusal threw (pins read twice, QA T1.23j F1)")
        assertEquals(EnrolmentRefusal.BAD_PINS, result.getOrNull())
    }

    /** A list of one pin that empties itself on the first read of its size (a caller's clear() between reads). */
    private class EmptiedOnSize(
        pin: String,
    ) : AbstractList<String>() {
        private val pins = mutableListOf(pin)

        override val size: Int
            get() = pins.size.also { pins.clear() }

        override fun get(index: Int): String = pins[index]
    }

    private companion object {
        const val VALID_URLS = 5
        const val NINE = 9
        const val SHA1_CHARS = 27
    }
}
