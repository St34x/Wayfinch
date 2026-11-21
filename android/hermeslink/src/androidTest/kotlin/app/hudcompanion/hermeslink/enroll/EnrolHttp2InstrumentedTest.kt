// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator

/**
 * The enrol POST over HTTP/2 (the default ALPN of the fixture): a stream the server refuses after it read the request
 * is never sent again. MockWebServer applies `RESET_STREAM_AT_START` on HTTP/2 connections only; on HTTP/1.1 it would
 * answer, so a `NoAnswer` here also shows the connection was HTTP/2. The one-shot body and the client's
 * `retryOnConnectionFailure(false)` guard the resend together; this row shows the pair holds on the HTTP/2 path.
 */
@RunWith(AndroidJUnit4::class)
class EnrolHttp2InstrumentedTest {
    private val fx = DeviceTlsFixture()
    private val log = EnrolAnswerLog { }
    private val key =
        EnrolmentKey(
            "hermeslink-id-h2",
            KeyLevel.SOFTWARE,
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(EC_BITS) }
                .generateKeyPair(),
        )

    @After
    fun tearDown() {
        fx.server.shutdown()
    }

    @Test
    fun anHttp2StreamRefusedAfterTheRequestIsNotSentAgainOneRequestAndNoAnswer() {
        fx.serve()
        val refused = MockResponse().setSocketPolicy(SocketPolicy.RESET_STREAM_AT_START)
        refused.http2ErrorCode = REFUSED_STREAM
        fx.server.enqueue(refused)
        fx.server.enqueue(MockResponse().setResponseCode(OK))
        val client = EnrolClient(log, fx.clientTrust.trustManager, EnrolClient.ENROL_WAIT)
        val payload = EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, CODE, listOf(fx.rootPin()))
        val outcome = client.send(payload, checkNotNull(client.prepare(payload, key)))
        assertTrue("no answer over HTTP/2: $outcome", outcome is EnrolOutcome.NoAnswer)
        assertEquals("requests", 1, fx.server.requestCount)
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val OK = 200
        const val EC_BITS = 256
        const val REFUSED_STREAM = 7
    }
}
