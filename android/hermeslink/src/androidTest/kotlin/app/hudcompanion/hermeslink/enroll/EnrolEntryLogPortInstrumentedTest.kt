// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.identity.EcKeyGenerator
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Every line the three log ports of the facade's graph (answer, identity, revocation) receive, in order. */
private class RecordingLog : LinkLog {
    val lines = CopyOnWriteArrayList<String>()

    override fun code(code: String) {
        lines += code
    }

    override fun line(text: String) {
        lines += text
    }
}

/**
 * T1.23k0 "no secret at the log port", beyond the one success run of [EnrolEntryInstrumentedTest]: a recording
 * [LinkLog] sits where the shipped [NoLinkLog] does, behind the facade's test constructor, and every path of the
 * facade that reaches a log call is driven (an issued answer whose certificate matches the key, error answers that
 * echo the token and the code, a hand-built payload the client refuses, a server that is gone, a kept marker, a
 * fresh key). No line holds the token, the one-time code, the certificate, a pin, the key's public bytes or its
 * alias, in any common encoding, and no line looks like a dump (a PEM header, a base64 run, a long line).
 */
@RunWith(AndroidJUnit4::class)
class EnrolEntryLogPortInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fx = DeviceTlsFixture()
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val log = RecordingLog()
    private val secrets = mutableListOf(TOKEN, CODE, BAD_CODE, ECHOED)

    @After
    fun tearDown() {
        fx.server.shutdown()
        val entry = EnrolEntry.get(context)
        entry.marker.clear()
        entry.identity.tokens.wipe()
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .forEach(keyStore::deleteEntry)
    }

    @Test
    fun anIssuedAnswerForTheKeyLogsNeitherTokenCertificateKeyNorCode() {
        fx.serve()
        val pair = ecPair()
        val key = softwareKey(pair)
        val cert = ecCert(pair)
        fx.server.enqueue(issued(cert))
        watch(key, cert)
        val result = entry().run(payload(), key)
        assertEquals("requests ($result)", 1, fx.server.requestCount)
        assertSeen("enrol_answer status=200 outcome=ISSUED", "enrol_result outcome=")
        assertNoSecret()
    }

    @Test
    fun errorAnswersThatEchoTheTokenTheCodeAndACertificateLogOnlyTheirOutcome() {
        fx.serve()
        val pem = ecCert(ecPair())
        val echo = """{"token":"$TOKEN","code":"$CODE","cert":"${pem.replace("\n", "\\n")}","note":"$ECHOED"}"""
        val statuses = listOf(BAD_REQUEST, NOT_FOUND, TOO_LARGE, TOO_MANY, UNAVAILABLE, SERVER_ERROR)
        statuses.forEach { fx.server.enqueue(MockResponse().setResponseCode(it).setBody(echo)) }
        fx.server.enqueue(MockResponse().setResponseCode(OK).setBody("not json $echo"))
        fx.server.enqueue(MockResponse().setResponseCode(OK).setBody(echo)) // wrong key set: a bad answer
        val entry = entry()
        repeat(statuses.size + 2) {
            val key = softwareKey(ecPair())
            watch(key, pem)
            entry.run(payload(), key)
        }
        assertEquals("requests", statuses.size + 2, fx.server.requestCount)
        assertSeen("enrol_answer status=500", "enrol_answer status=200 outcome=BAD_ANSWER")
        assertNoSecret()
    }

    @Test
    fun aPayloadTheClientRefusesLogsNoCodeAndNoPin() {
        fx.serve()
        val entry = entry()
        val pin = fx.rootPin()
        val badCode = parsed(fx.origin(), BAD_CODE, pin)
        val badPins = parsed(fx.origin(), CODE, PIN_TEXT)
        val badOrigin = parsed(fx.origin() + "/x", CODE, pin)
        listOf(badCode, badPins, badOrigin).forEach { entry.run(it, softwareKey(ecPair())) }
        assertEquals("requests", 0, fx.server.requestCount)
        secrets += PIN_TEXT
        watch(null, null)
        assertSeen("enrol_prepare outcome=", "enrol_send refused reason=")
        assertNoSecret()
    }

    @Test
    fun aServerThatIsGoneLogsTheErrorTypeNotItsMessageOrAddress() {
        fx.serve()
        val entry = entry()
        val port = fx.server.port
        fx.server.shutdown()
        entry.run(payload(), softwareKey(ecPair()))
        secrets += listOf("127.0.0.1", ":$port")
        watch(null, null)
        assertSeen("enrol_no_answer error=")
        assertNoSecret()
    }

    @Test
    fun aKeptMarkerStartupCheckAndThePendingProbeLogNoAliasOrSecret() {
        fx.serve()
        fx.server.enqueue(MockResponse().setResponseCode(UNAVAILABLE).setBody(ECHOED))
        val entry = entry()
        assertTrue(entry.marker.write(KEPT_ALIAS))
        assertTrue(entry.hasPendingMarker())
        entry.startupCheck()
        entry.run(payload(), softwareKey(ecPair())) // a marker still there is handled by the full check first
        entry.hasPendingMarker()
        secrets += KEPT_ALIAS
        watch(null, null)
        assertSeen("enrol_answer status=503")
        assertNoSecret()
    }

    @Test
    fun aFreshKeyLogsNoKeyMaterial() {
        val entry = EnrolEntry(context, keystoreGenerator(), fx.clientTrust.trustManager, log)
        val attempt = entry.newEnrolmentKey()
        assertSeen("identity key level=")
        (attempt as? KeyAttempt.Created)?.key?.let { watch(it, null) }
        assertNoSecret()
    }

    private fun entry(): EnrolEntry =
        EnrolEntry(context, EcKeyGenerator { error("no key made") }, fx.clientTrust.trustManager, log)

    private fun keystoreGenerator() =
        EcKeyGenerator { spec ->
            KeyPairGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
                .apply { initialize(spec) }
                .generateKeyPair()
        }

    private fun parsed(
        origin: String,
        code: String,
        pin: String,
    ) = EnrolmentPayload.Parsed(origin, DeviceTlsFixture.HOST, code, listOf(pin))

    private fun payload() = parsed(fx.origin(), CODE, fx.rootPin())

    private fun ecPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(EC_BITS) }.generateKeyPair()

    private fun ecCert(pair: KeyPair): String {
        val held =
            HeldCertificate
                .Builder()
                .commonName("device")
                .keyPair(pair)
                .build()
        return held.certificatePem()
    }

    private fun softwareKey(pair: KeyPair): EnrolmentKey =
        EnrolmentKey("hermeslink-id-t123k0-" + UUID.randomUUID().toString().take(UUID_CHARS), KeyLevel.SOFTWARE, pair)

    private fun issued(pem: String): MockResponse {
        val body = """{"cert":"${pem.replace("\n", "\\n")}","token":"$TOKEN","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(body)
    }

    /** Adds what [key] and [pem] would leak (the pins, the key's bytes, its alias) to the values no line may hold. */
    private fun watch(
        key: EnrolmentKey?,
        pem: String?,
    ) {
        secrets += listOf(fx.rootPin(), fx.rootPin().removePrefix("sha256/"))
        if (pem != null) {
            secrets += pem
            secrets += pem.lines().filter { it.length > PEM_LINE && !it.startsWith("-----") }
        }
        if (key != null) {
            secrets += key.alias
            secrets += encodings(key.spkiDer())
        }
    }

    private fun encodings(bytes: ByteArray): List<String> =
        listOf(
            Base64.getEncoder().encodeToString(bytes),
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
            bytes.joinToString("") { "%02x".format(it) },
            bytes.joinToString("") { "%02X".format(it) },
        )

    private fun assertSeen(vararg prefixes: String) {
        prefixes.forEach { p ->
            assertTrue("no log line starts with '$p': ${log.lines}", log.lines.any { it.startsWith(p) })
        }
    }

    private fun assertNoSecret() {
        assertTrue("nothing reached the log port", log.lines.isNotEmpty())
        log.lines.forEach { line ->
            secrets.filter { it.isNotEmpty() }.forEach { assertFalse("'$line' holds a secret", it in line) }
            assertFalse("a PEM header in '$line'", "-----" in line)
            assertFalse("a base64 run in '$line'", BASE64_RUN.containsMatchIn(line))
            assertTrue("a long line: '$line'", line.length <= MAX_LINE)
        }
    }

    private companion object {
        const val CODE = "pLaNtEdCoDeT123k0xYzAb"
        const val BAD_CODE = "planted bad code !!"
        const val TOKEN = "plantedEnrolTokenT123k0_q7W"
        const val ECHOED = "echoedByTheServerT123k0"
        const val KEPT_ALIAS = "hermeslink-id-kept-t123k0-log"
        const val PIN_TEXT = "sha256/plantedPinTextT123k0NotCanonical"
        val BASE64_RUN = Regex("(?=[A-Za-z0-9+/]*[0-9+/])[A-Za-z0-9+/]{24,}") // a type name has no digit
        const val MAX_LINE = 120
        const val PEM_LINE = 30
        const val OK = 200
        const val BAD_REQUEST = 400
        const val NOT_FOUND = 404
        const val TOO_LARGE = 413
        const val TOO_MANY = 429
        const val UNAVAILABLE = 503
        const val SERVER_ERROR = 500
        const val EC_BITS = 256
        const val UUID_CHARS = 8
    }
}
