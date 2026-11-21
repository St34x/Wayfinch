// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * QA T1.23n r1 (SEC T1.23j I-1 as the KDoc of `EnrolClient.send` now states it): a pin list whose own `size` throws
 * still throws out of `send`, and nothing is sent. The caller (`EnrolAttempt.run`) catches it as a failed `send`.
 */
class EnrolClientThrowingPinListTest {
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

    @Test
    fun `a pin list whose own size throws makes send throw and sends no request`() {
        fx.serve()
        val good = EnrolmentPayload.Parsed(fx.origin(server), server.hostName, CODE, listOf(fx.rootPin()))
        val ready = checkNotNull(enrol.prepare(good, key))
        val broken = good.copy(pins = BrokenPins())
        assertThrows(IllegalStateException::class.java) { enrol.send(broken, ready) }
        assertEquals(0, server.requestCount, "requests")
        assertEquals(emptyList<String>(), lines.toList(), "log lines")
    }

    private class BrokenPins : AbstractList<String>() {
        override val size: Int get() = error("size broke")

        override fun get(index: Int): String = error("get broke")
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val EC_BITS = 256
        const val WAIT_S = 20L
    }
}
