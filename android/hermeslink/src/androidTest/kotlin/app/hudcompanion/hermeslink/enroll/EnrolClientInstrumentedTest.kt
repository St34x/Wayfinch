// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.CookieJar
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SAT-PL-44, SAT-PL-45 (first half) and SAT-PL-47 on the emulator: the enrol POST over HTTPS MockWebServer with the
 * T1.24 device TLS fixture (a pinned server root and an unrelated root, both trusted by the client). Throwaway keys
 * and a fake token made at test time.
 */
@RunWith(AndroidJUnit4::class)
class EnrolClientInstrumentedTest {
    private val fx = DeviceTlsFixture()
    private val lines = CopyOnWriteArrayList<String>()
    private val log =
        EnrolAnswerLog {
            lines += it
            println(it) // Android routes System.out to logcat (I System.out), so the scan below sees every line
        }
    private val key =
        EnrolmentKey(
            "hermeslink-id-test",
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

    private fun payload(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, CODE, listOf(fx.rootPin()))

    private fun send(wait: Duration = EnrolClient.ENROL_WAIT): EnrolOutcome {
        val client = EnrolClient(log, fx.clientTrust.trustManager, wait)
        val payload = payload()
        return client.send(payload, checkNotNull(client.prepare(payload, key)))
    }

    private fun issued(token: String): MockResponse {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val body = """{"cert":"${pem.replace("\n", "\\n")}","token":"$token","deviceId":"0123456789abcdef"}"""
        return MockResponse()
            .setResponseCode(OK)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
    }

    @Test
    fun satPl44RootOutsideThePayloadPinsIsRefusedBeforeAnyRequestBody() {
        fx.serve(signer = fx.unrelatedRoot)
        fx.server.enqueue(issued(TOKEN))
        val outcome = send()
        assertEquals(EnrolOutcome.NotSent("UNVERIFIED"), outcome) // T1.389: refused before the request left
        assertEquals("requests", 0, fx.server.requestCount)
    }

    @Test
    fun secS2LeafForAnotherHostUnderThePinnedRootIsRefusedBeforeAnyRequest() {
        fx.serve(san = "other.invalid") // signed by the pinned root's intermediate: only the host check refuses it
        fx.server.enqueue(issued(TOKEN))
        val outcome = send()
        assertEquals(EnrolOutcome.NotSent("UNVERIFIED"), outcome) // T1.389: refused before the request left
        assertEquals("requests", 0, fx.server.requestCount)
    }

    @Test
    fun satPl44PinnedRootGivesOnePostOfTheThreeKeysToOriginEnroll() {
        fx.serve()
        fx.server.enqueue(issued(TOKEN))
        val outcome = send()
        assertTrue(outcome.toString(), (outcome as EnrolOutcome.Answered).answer is EnrolAnswer.Issued)
        assertEquals("requests", 1, fx.server.requestCount)
        val recorded = fx.taken()
        assertEquals("POST", recorded.method)
        assertEquals(fx.origin() + "/enroll", recorded.requestUrl.toString())
        assertEquals("application/json", recorded.getHeader("Content-Type"))
        val keys = JSONObject(recorded.body.readUtf8()).keys().asSequence().toSet()
        assertEquals(setOf("spki", "code", "signature"), keys)
    }

    @Test
    fun satPl45ConnectionDroppedAfterTheRequestGivesExactlyOneRequest() {
        fx.serve()
        fx.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        fx.server.enqueue(issued(TOKEN))
        val outcome = send()
        assertTrue(outcome.toString(), outcome is EnrolOutcome.NoAnswer)
        assertEquals("requests", 1, fx.server.requestCount)
        assertFalse(EnrolClient(log).client(payload()).retryOnConnectionFailure)
    }

    @Test
    fun satPl45ServerThatNeverAnswersGivesOneRequestAndTheWaitIs360s() {
        fx.serve()
        fx.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        fx.server.enqueue(issued(TOKEN))
        val outcome = send(Duration.ofSeconds(2))
        assertTrue(outcome.toString(), outcome is EnrolOutcome.NoAnswer)
        assertEquals("requests", 1, fx.server.requestCount)
        val shipped = EnrolClient(log).client(payload())
        assertTrue("read", shipped.readTimeoutMillis >= WAIT_MS)
        assertTrue("call", shipped.callTimeoutMillis >= WAIT_MS)
    }

    @Test
    fun satPl47NoCacheNoCookieJarAndThePlantedTokenNeverReachesLogcat() {
        fx.serve() // first: reading the port of a stopped MockWebServer starts it, and serve() could not start it again
        val shipped = EnrolClient(log).client(payload())
        assertNull("cache", shipped.cache)
        assertSame(CookieJar.NO_COOKIES, shipped.cookieJar)
        fx.server.enqueue(issued(TOKEN))
        val answer = (send() as EnrolOutcome.Answered).answer
        assertEquals(TOKEN, (answer as EnrolAnswer.Issued).token)
        assertTrue(lines.toString(), lines.contains("enrol_answer status=200 outcome=ISSUED"))
        assertFalse(lines.toString(), lines.any { TOKEN in it })
        val logcat = logcatWith("enrol_answer status=200 outcome=ISSUED")
        assertFalse("token in logcat", TOKEN in logcat)
    }

    /** `logcat -d` once it shows [marker] (the scan sees our lines), at most about 5 s. */
    private fun logcatWith(marker: String): String {
        var text = ""
        repeat(LOGCAT_TRIES) {
            text = logcat()
            if (marker in text) return text
            Thread.sleep(LOGCAT_PAUSE_MS)
        }
        error("logcat never showed the marker")
    }

    private fun logcat(): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("logcat -d")
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val TOKEN = "plantedEnrolTokenT123b_x9Q"
        const val OK = 200
        const val WAIT_MS = 360_000
        const val EC_BITS = 256
        const val LOGCAT_TRIES = 25
        const val LOGCAT_PAUSE_MS = 200L
    }
}
