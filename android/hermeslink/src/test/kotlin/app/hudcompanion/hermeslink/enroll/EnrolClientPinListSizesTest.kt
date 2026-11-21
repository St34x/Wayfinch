// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * `send` with pin lists of 0, 1, 2 and 9 entries and with lists that change between reads, on a live TLS server: a
 * refused list sends no request and logs one line; a sendable list posts once under the pin of the server's root.
 * Throwaway keys made at test time.
 */
class EnrolClientPinListSizesTest {
    private val fx = TlsFixture()
    private val server = fx.server
    private val lines = CopyOnWriteArrayList<String>()
    private val enrol =
        EnrolClient(EnrolAnswerLog { lines += it }, fx.clientTrust.trustManager, Duration.ofSeconds(WAIT_S))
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

    private fun pinOf(n: Int): String =
        "sha256/" + Base64.getEncoder().encodeToString(ByteArray(PIN_BYTES) { n.toByte() })

    private fun issued(): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val json = """{"cert":"${pem.replace("\n", "\\n")}","token":"pinSizeTokenQ4","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(json)
    }

    private fun payload(pins: List<String>) = EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, pins)

    private fun sendWith(pins: List<String>): EnrolOutcome {
        val p = payload(pins)
        return enrol.send(p, checkNotNull(enrol.prepare(p, key)))
    }

    private fun assertIssued(outcome: EnrolOutcome) =
        assertTrue((outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued, outcome.toString())

    @Test
    fun `a list of no pin or of nine pins sends nothing and logs one line`() {
        fx.serve()
        server.enqueue(issued())
        val nine = listOf(fx.rootPin()) + (1..MAX_PINS).map(::pinOf)
        assertEquals(MAX_PINS + 1, nine.size, "premise: nine distinct pins, the root among them")
        assertEquals(MAX_PINS + 1, nine.toSet().size)
        assertEquals(EnrolOutcome.NotSent("BAD_PINS"), sendWith(emptyList()))
        assertEquals(EnrolOutcome.NotSent("BAD_PINS"), sendWith(nine))
        assertEquals(0, server.requestCount, "requests")
        assertEquals(List(2) { "enrol_send refused reason=BAD_PINS" }, lines.toList())
    }

    @Test
    fun `a list of one pin or of two pins posts once, the root among them`() {
        fx.serve()
        server.enqueue(issued())
        server.enqueue(issued())
        assertIssued(sendWith(listOf(fx.rootPin())))
        assertIssued(sendWith(listOf(pinOf(1), fx.rootPin())))
        assertEquals(2, server.requestCount, "requests")
        assertEquals(List(2) { "enrol_answer status=200 outcome=ISSUED" }, lines.toList())
    }

    @Test
    fun `a well-formed pin that is not the server's root gives no answer and no request`() {
        fx.serve()
        server.enqueue(issued())
        val outcome = sendWith(listOf(pinOf(1), pinOf(2)))
        assertEquals(EnrolOutcome.NotSent(NOT_SENT_UNVERIFIED), outcome) // T1.389: refused before the request left
        assertEquals(0, server.requestCount, "requests")
    }

    @Test
    fun `a list that holds nine pins on its first read is refused though it shrinks afterwards`() {
        fx.serve()
        server.enqueue(issued())
        val nine = listOf(fx.rootPin()) + (1..MAX_PINS).map(::pinOf)
        val outcome = sendWith(PhasedPins(nine, listOf(fx.rootPin())))
        assertEquals(EnrolOutcome.NotSent("BAD_PINS"), outcome)
        assertEquals(0, server.requestCount, "requests")
    }

    @Test
    fun `a list that holds one pin on its first read posts once though it grows to nine afterwards`() {
        fx.serve()
        server.enqueue(issued())
        val nine = listOf(fx.rootPin()) + (1..MAX_PINS).map(::pinOf)
        val outcome = runCatching { sendWith(PhasedPins(listOf(fx.rootPin()), nine)) }
        assertNull(outcome.exceptionOrNull(), "send threw")
        assertIssued(outcome.getOrThrow())
        assertEquals(1, server.requestCount, "requests")
    }

    @Test
    fun `a list that holds a pin of the wrong shape after its first read is not what is pinned`() {
        fx.serve()
        server.enqueue(issued())
        val outcome = runCatching { sendWith(PhasedPins(listOf(fx.rootPin()), listOf("sha256/AAAA", "junk"))) }
        assertNull(outcome.exceptionOrNull(), "send threw")
        assertIssued(outcome.getOrThrow())
        assertEquals(1, server.requestCount, "requests")
    }

    /**
     * A list that shows the first of [phases] to its first read of the elements, the second to the next, and so on.
     * A read of the elements is a traversal or a `get(0)` (what `toList()` does on a one-pin list); `size` alone
     * does not move it.
     */
    private class PhasedPins(
        private vararg val phases: List<String>,
    ) : AbstractList<String>() {
        private var phase = 0

        private fun served(): List<String> = phases[phase].also { phase = minOf(phase + 1, phases.lastIndex) }

        override val size: Int get() = phases[phase].size

        override fun get(index: Int): String = if (index == 0) served()[0] else phases[phase][index]

        override fun iterator(): Iterator<String> = served().iterator()
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val EC_BITS = 256
        const val WAIT_S = 20L
        const val PIN_BYTES = 32
        const val MAX_PINS = 8
    }
}
