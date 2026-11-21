// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlag
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.enroll.LinkLog
import app.hudcompanion.hermeslink.identity.EcKeyGenerator
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.LinkEntry
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.util.UUID

/**
 * T1.338 "no secret in Logcat" (SEC T1.23k0 I-6): the `EnrolEntry` test seam with [AppLog] as its log; one enrolment
 * run, one revocation and one identity failure against MockWebServer with a planted token, one-time code, PEM and pin.
 * The test reads Logcat (`logcat -d -v raw --pid=<own pid> -s HudLink:I` after `logcat -c`, through the shell of
 * `UiAutomation`) and finds the expected event words and none of the planted values; exceptions whose message holds
 * the code are logged by type name only. The planted negative (a [LinkLog] that appends the token to each port line
 * before [AppLog]) must fail the absence check. One log for the graph (I10): `LinkEntry.get` logs through
 * `EnrolEntry.get(app).log`, which is [AppLog].
 */
@RunWith(AndroidJUnit4::class)
class AppLogLogcatInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fx = DeviceTlsFixture()
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @After
    fun tearDown() {
        fx.server.shutdown()
        val entry = EnrolEntry.get(context)
        entry.marker.clear()
        entry.identity.tokens.wipe()
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith(ALIAS_PREFIX) }
            .forEach(keyStore::deleteEntry)
    }

    @Test
    fun theShippedGraphLogsThroughTheOneAppLog() {
        assertSame(AppLog, EnrolEntry.get(context).log)
        val seams = LinkEntry::class.java.getDeclaredField("log").apply { isAccessible = true }
        assertSame(AppLog, seams.get(LinkEntry.get(context)))
    }

    @Test
    fun enrolmentRevocationAndIdentityFailureReachLogcatAsWordsOnly() {
        val lines = logcat { drive(AppLog) }
        assertTrue("no HudLink line: $lines", lines.isNotEmpty())
        WORDS_SEEN.forEach { w -> assertTrue("no '$w' line in $lines", lines.any { it.startsWith(w) }) }
        assertTrue("the exception type is missing: $lines", lines.any { "IllegalStateException" in it })
        assertEquals(emptyList<String>(), leaks(lines))
    }

    @Test
    fun aPortLineCarryingTheTokenFailsTheAbsenceCheck() {
        val leaky =
            object : LinkLog {
                override fun code(code: String) = AppLog.code("$code $TOKEN")

                override fun line(text: String) = AppLog.line("$text $TOKEN")
            }
        val lines = logcat { drive(leaky) }
        assertTrue("the planted token did not reach Logcat: $lines", leaks(lines).isNotEmpty())
    }

    /** One enrolment run (an issued answer), one identity failure and one revocation, all logging to [log]. */
    private fun drive(log: LinkLog) {
        fx.serve()
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(EC_BITS) }.generateKeyPair()
        val pem = pem(pair)
        fx.server.enqueue(issued(pem))
        val failingKeys = EcKeyGenerator { throw ProviderException(CODE) }
        val entry = EnrolEntry(context, failingKeys, fx.clientTrust.trustManager, log)
        val payload = EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, CODE, listOf(fx.rootPin()))
        entry.run(payload, EnrolmentKey(ALIAS_PREFIX + UUID.randomUUID(), KeyLevel.SOFTWARE, pair))
        entry.newEnrolmentKey()
        val sequence = RevocationSequence(MemoryFlag(), log)
        sequence.register(RevocationStep.WIPE_SECRETS) { error("$CODE $TOKEN") }
        sequence.run()
        planted += listOf(pem, fx.rootPin(), fx.rootPin().removePrefix("sha256/"))
        planted += pem.lines().filter { it.length > PEM_LINE && !it.startsWith("-----") }
    }

    private val planted = mutableListOf(TOKEN, CODE)

    private fun leaks(lines: List<String>): List<String> =
        lines.filter { line -> "-----" in line || planted.any { it.isNotEmpty() && it in line } }

    private fun logcat(block: () -> Unit): List<String> {
        shell("logcat -c")
        block()
        val out = shell("logcat -d -v raw --pid=${Process.myPid()} -s HudLink:I")
        return out.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("---------") }
    }

    private fun shell(command: String): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString() }
    }

    private fun pem(pair: KeyPair): String =
        HeldCertificate
            .Builder()
            .commonName("device")
            .keyPair(pair)
            .build()
            .certificatePem()

    private fun issued(pem: String): MockResponse {
        val body = """{"cert":"${pem.replace("\n", "\\n")}","token":"$TOKEN","deviceId":"0123456789abcdef"}"""
        return MockResponse().setResponseCode(OK).setHeader("Content-Type", "application/json").setBody(body)
    }

    private class MemoryFlag : RevokedFlag {
        private var revoked: String? = null

        override fun isSet(): Boolean = revoked != null

        override fun set(revokedIdentity: String) {
            revoked = revokedIdentity
        }

        override fun clearAfterNewEnrolment(newIdentity: String): Boolean {
            revoked = null
            return true
        }
    }

    private companion object {
        const val CODE = "pLaNtEdCoDeT1338xYzAbQ"
        const val TOKEN = "plantedEnrolTokenT1338_q7W"
        const val ALIAS_PREFIX = "hermeslink-id-t1338-"
        val WORDS_SEEN = listOf("enrol_answer status=200", "enrol_result outcome=", "identity ", "revoke step=3")
        const val PEM_LINE = 30
        const val OK = 200
        const val EC_BITS = 256
    }
}
