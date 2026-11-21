// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.enroll.EnrolmentRefusal
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One table of origins and pin lists, judged three ways that must agree: what `EnrolmentPayload.parse` says about
 * the input, what `send()` does with the same text as a hand-built payload, and whether the internal `client()`
 * will build a client for it. A refused case must be `NotSent` with exactly one log
 * line, no request on the MockWebServer and a `client()` that throws; a case the parser accepts must be sent once.
 * The table is data: a verdict that differs from the parser's is reported with the case name, all at once.
 */
class EnrolClientRefusalAgreementTest {
    private val fx = TlsFixture()
    private val server = fx.server
    private val lines = CopyOnWriteArrayList<String>()
    private val log = EnrolAnswerLog { lines += it }
    private val key =
        EnrolmentKey(
            "hermeslink-id-test",
            KeyLevel.SOFTWARE,
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(EC_BITS) }
                .generateKeyPair(),
        )

    @AfterEach
    fun stop() = server.shutdown()

    private enum class Kind { SENDABLE, ORIGIN, PINS }

    private class Case(
        val name: String,
        val url: String,
        val pins: List<String>,
        val kind: Kind,
    )

    private fun enrol() = EnrolClient(log, fx.clientTrust.trustManager, Duration.ofSeconds(WAIT_S))

    private fun pinOf(
        n: Int,
        size: Int = PIN_BYTES,
    ): String = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(size) { n.toByte() })

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"agreeTokenR3x","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
    }

    private fun escaped(c: Char): String =
        when {
            c == '"' || c == '\\' -> "\\$c"
            c < ' ' -> "\\u%04x".format(c.code)
            else -> c.toString()
        }

    private fun json(text: String): String = text.map(::escaped).joinToString("", "\"", "\"")

    private fun link(case: Case): String {
        val pins = case.pins.joinToString(",") { json(it) }
        val body = """{"version":1,"url":${json(case.url)},"code":"$CODE","pins":[$pins]}"""
        return "wayfinch://enroll#" + Base64.getUrlEncoder().withoutPadding().encodeToString(body.toByteArray())
    }

    private fun verdict(case: Case): Kind? =
        when (val parsed = EnrolmentPayload.parse(link(case))) {
            is EnrolmentPayload.Parsed -> Kind.SENDABLE
            is EnrolmentPayload.Refused -> refusedKind(parsed.reason)
        }

    private fun refusedKind(reason: EnrolmentRefusal): Kind? =
        when (reason) {
            EnrolmentRefusal.BAD_URL, EnrolmentRefusal.BAD_HOST -> Kind.ORIGIN
            EnrolmentRefusal.BAD_PINS -> Kind.PINS
            else -> null
        }

    private fun problems(cases: List<Case>): List<String> {
        repeat(cases.count { it.kind == Kind.SENDABLE }) { server.enqueue(issued()) }
        return cases.flatMap(::judged)
    }

    private fun judged(case: Case): List<String> {
        val parser = verdict(case)
        return when {
            parser != case.kind -> listOf("${case.name}: the parser says $parser, the table says ${case.kind}")
            case.kind == Kind.SENDABLE -> sendable(case)
            else -> refused(case)
        }.map { "${case.name}: $it" }
    }

    private fun sendable(case: Case): List<String> {
        val parsed = EnrolmentPayload.parse(link(case)) as EnrolmentPayload.Parsed
        val found = mutableListOf<String>()
        if (unsendable(parsed) != null) found += "unsendable gave ${unsendable(parsed)} for the parser's own output"
        if (runCatching { enrol().client(parsed) }.isFailure) found += "client() refused the parser's own output"
        val before = server.requestCount
        val enrol = enrol()
        val outcome = enrol.send(parsed, checkNotNull(enrol.prepare(parsed, key)))
        if ((outcome as? EnrolOutcome.Answered)?.answer !is EnrolAnswer.Issued) found += "send gave $outcome"
        if (server.requestCount != before + 1) found += "${server.requestCount - before} requests, not one"
        return found
    }

    private fun refused(case: Case): List<String> {
        val reason = if (case.kind == Kind.ORIGIN) "BAD_ORIGIN" else "BAD_PINS"
        val hand = EnrolmentPayload.Parsed(case.url, originHost(case.url), CODE, case.pins)
        val found = mutableListOf<String>()
        if (unsendable(hand) != reason) found += "unsendable gave ${unsendable(hand)}, not $reason"
        val thrown = runCatching { enrol().client(hand) }.exceptionOrNull()
        if (thrown !is IllegalStateException || thrown.message != UNSENDABLE_MESSAGE) found += "client() gave $thrown"
        val requests = server.requestCount
        val logged = lines.size
        val enrol = enrol()
        val outcome = enrol.send(hand, checkNotNull(enrol.prepare(hand, key)))
        if (outcome != EnrolOutcome.NotSent(reason)) found += "send gave $outcome, not NotSent($reason)"
        if (server.requestCount != requests) found += "${server.requestCount - requests} requests left"
        if (lines.drop(logged) != listOf("enrol_send refused reason=$reason")) found += "log ${lines.drop(logged)}"
        return found
    }

    @Test
    fun `an origin is refused by the parser, send and client together or by none of them`() {
        fx.serve()
        val hp = "${server.hostName}:${server.port}"
        val port = server.port
        val bad = listOf("localhost:0$port", "localhost:0", "localhost:65536", "localhost:", "localhost:$port:$port")
        val hosts = listOf("localhost.:$port", "0x7f.1:$port", "127.1:$port", "2130706433:$port", "0177.0.0.1:$port")
        val odd = listOf("[::1]:$port", "b\u00fccher.example:$port", "%6cocalhost:$port", "local host:$port")
        val cases =
            listOf(
                origin("plain", "https://$hp", Kind.SENDABLE),
                origin("upper-case host", "https://LOCALHOST:$port", Kind.SENDABLE),
                origin("trailing slash, normalised by the parser", "https://$hp/", Kind.SENDABLE),
            ) +
                listOf(
                    "user info" to "https://user:pw@$hp",
                    "empty user info" to "https://@$hp",
                    "path" to "https://$hp/path",
                    "double slash" to "https://$hp//",
                    "empty query" to "https://$hp/?",
                    "query" to "https://$hp?x=1",
                    "bare question mark" to "https://$hp?",
                    "fragment" to "https://$hp#f",
                    "bare hash" to "https://$hp#",
                    "backslash path" to "https://$hp\\path",
                    "upper-case scheme" to "HTTPS://$hp",
                    "mixed-case scheme" to "Https://$hp",
                    "http" to "http://$hp",
                    "other scheme" to "ftp://$hp",
                    "leading space" to " https://$hp",
                    "trailing space" to "https://$hp ",
                    "trailing newline" to "https://$hp\n",
                    "NUL after the path slash" to "https://$hp/\u0000",
                    "tab in the host" to "https://lo\tcalhost:$port",
                ).map { (name, url) -> origin(name, url, Kind.ORIGIN) } +
                (bad + hosts + odd).map { origin("authority $it", "https://$it", Kind.ORIGIN) }
        assertEquals(emptyList<String>(), problems(cases))
    }

    private fun origin(
        name: String,
        url: String,
        kind: Kind,
    ) = Case(name, url, listOf(fx.rootPin()), kind)

    @Test
    fun `a trailing slash is the one origin the parser drops and a hand-built payload may not carry`() {
        fx.serve()
        val plain = fx.origin(server)
        val parsed = EnrolmentPayload.parse(link(origin("slash", "$plain/", Kind.SENDABLE)))
        assertEquals(plain, (parsed as EnrolmentPayload.Parsed).origin, "premise: the parser gives the origin back")
        val hand = parsed.copy(origin = "$plain/")
        assertEquals("BAD_ORIGIN", unsendable(hand))
        assertNull(unsendable(parsed))
    }

    @Test
    fun `a pin list is refused by the parser, send and client together or by none of them`() {
        fx.serve()
        val root = fx.rootPin()
        val url = fx.origin(server)
        val base64 = root.removePrefix("sha256/")
        val sha1 = "sha1/" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(ByteArray(1)))
        val others = (1..MAX_PINS).map(::pinOf)
        val padBits = base64.substring(0, base64.length - 2) + 'B' + "="
        val urlSafe = Base64.getUrlEncoder().encodeToString(ByteArray(PIN_BYTES) { FB })
        val cases =
            listOf(
                Case("eight pins with the root", url, listOf(root) + others.take(MAX_PINS - 1), Kind.SENDABLE),
                Case("the root alone", url, listOf(root), Kind.SENDABLE),
            ) +
                listOf(
                    "no pin" to emptyList(),
                    "nine pins with the root" to listOf(root) + others,
                    "the root twice" to listOf(root, root),
                    "the root, another, the root" to listOf(root, pinOf(1), root),
                    "another, the root, the first again" to listOf(pinOf(1), root, pinOf(1)),
                    "the eighth pin repeats the first" to listOf(root) + others.take(MAX_PINS - 2) + root,
                    "the last two pins are equal" to listOf(root) + others.take(MAX_PINS - 2) + others[MAX_PINS - 3],
                    "a repeat deep in a list of five" to listOf(pinOf(1), pinOf(2), pinOf(3), root, pinOf(1)),
                    "a sha1 pin alone" to listOf(sha1),
                    "a sha1 pin beside the root" to listOf(root, sha1),
                    "a 31-byte pin alone" to listOf(pinOf(1, PIN_BYTES - 1)),
                    "a 33-byte pin beside the root" to listOf(root, pinOf(1, PIN_BYTES + 1)),
                    "a 0-byte pin" to listOf("sha256/"),
                    "an empty pin beside the root" to listOf(root, ""),
                    "the prefix in upper case" to listOf("SHA256/$base64"),
                    "no padding" to listOf(root.trimEnd('=')),
                    "a surplus pad character" to listOf("$root="),
                    "trailing space" to listOf("$root "),
                    "leading space" to listOf(" $root"),
                    "the URL-safe alphabet" to listOf("sha256/$urlSafe"),
                    "non-zero pad bits" to listOf("sha256/$padBits"),
                ).map { (name, pins) -> Case(name, url, pins, Kind.PINS) }
        assertEquals(emptyList<String>(), problems(cases))
    }

    private fun pinnerOf(payload: EnrolmentPayload.Parsed) = enrol().client(payload).certificatePinner

    @Test
    fun `client pins the list it checked, not a list that changed after the check`() {
        fx.serve()
        val checked = listOf(fx.rootPin(), pinOf(1))
        val shifting = ShiftingPins(first = checked, later = listOf(pinOf(2)))
        val pinner = pinnerOf(EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, shifting))
        assertEquals(checked.size, pinner.pins.size, "pins in the pinner")
        pinner.check(server.hostName, listOf(fx.serverRoot.certificate))
    }

    @Test
    fun `a pin list that changes on its second read sends nothing or sends the checked list, and never throws`() {
        fx.serve()
        server.enqueue(issued())
        val shifting = ShiftingPins(first = listOf(fx.rootPin(), pinOf(1)), later = emptyList())
        val payload = EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, shifting)
        val enrol = enrol()
        val ready = checkNotNull(enrol.prepare(payload, key))
        val result = runCatching { enrol.send(payload, ready) }
        assertNull(result.exceptionOrNull(), "send threw instead of giving an outcome")
        if (server.requestCount == 0) {
            assertEquals(EnrolOutcome.NotSent("BAD_PINS"), result.getOrNull())
        } else {
            assertEquals(1, server.requestCount, "requests")
            assertTrue(result.getOrNull() is EnrolOutcome.Answered, "$result")
        }
    }

    @Test
    fun `a one-pin list emptied between its size and its first element sends nothing and never throws`() {
        fx.serve()
        server.enqueue(issued())
        val emptied = EmptiedOnSize(fx.rootPin())
        val payload = EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, emptied)
        val enrol = enrol()
        val ready = checkNotNull(enrol.prepare(payload, key))
        emptied.armed = true
        val result = runCatching { enrol.send(payload, ready) }
        assertNull(result.exceptionOrNull(), "send threw instead of giving an outcome")
        assertEquals(EnrolOutcome.NotSent("BAD_PINS"), result.getOrNull())
        assertEquals(0, server.requestCount, "requests")
    }

    /** A list of one pin that, once [armed], empties itself on the first read of its size (a caller's clear()). */
    private class EmptiedOnSize(
        pin: String,
    ) : AbstractList<String>() {
        private val pins = mutableListOf(pin)
        var armed = false

        override val size: Int
            get() = pins.size.also { if (armed) pins.clear() }

        override fun get(index: Int): String = pins[index]
    }

    /** A list that shows [first] to its first traversal and [later] to every later one (a list mutated at will). */
    private class ShiftingPins(
        private val first: List<String>,
        private val later: List<String>,
    ) : AbstractList<String>() {
        private var traversals = 0
        private var shown = first

        override val size: Int get() = shown.size

        override fun get(index: Int): String = shown[index]

        override fun iterator(): Iterator<String> {
            shown = if (traversals++ == 0) first else later
            return shown.toList().iterator()
        }
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val PIN_BYTES = 32
        const val MAX_PINS = 8
        const val FB: Byte = -5
        const val UNSENDABLE_MESSAGE = "unsendable payload"
    }
}
