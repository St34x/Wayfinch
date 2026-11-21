// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.IdentityEntries
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.KeystoreEntries
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.revoke.WipePending
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolRequest
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.cancellation.CancellationException

/** The client seam: [prepare] runs the real client unless [prepareFails]; [send] counts, then throws or answers. */
private class SeamPort(
    private val real: EnrolClient,
) : EnrolPort {
    var prepareFails: Exception? = null
    var sendFails: Exception? = null
    var answer: EnrolOutcome? = null
    var sends = 0

    override fun prepare(
        payload: EnrolmentPayload.Parsed,
        key: EnrolmentKey,
    ): EnrolRequest.Ready? {
        prepareFails?.let { throw it }
        return real.prepare(payload, key)
    }

    override fun send(
        payload: EnrolmentPayload.Parsed,
        request: EnrolRequest.Ready,
    ): EnrolOutcome {
        sends++
        sendFails?.let { throw it }
        return checkNotNull(answer) { "no answer queued" }
    }
}

/** Preferences whose every `edit()` throws [SecurityException] with the planted message. */
private class ThrowingPrefs(
    inner: SharedPreferences,
) : SharedPreferences by inner {
    override fun edit(): SharedPreferences.Editor = throw SecurityException(PLANTED)
}

/** Preferences whose every `edit()` throws a [CancellationException] (an `IllegalStateException`). */
private class CancellingPrefs(
    inner: SharedPreferences,
) : SharedPreferences by inner {
    override fun edit(): SharedPreferences.Editor = throw CancellationException(PLANTED)
}

/** Preferences whose every `getString` throws [IllegalStateException] with the planted message. */
private class UnreadablePrefs(
    inner: SharedPreferences,
) : SharedPreferences by inner {
    override fun getString(
        key: String?,
        defValue: String?,
    ): String? = error(PLANTED)
}

/** The real Keystore entries, whose listing throws [IllegalStateException] with the planted message (N-5). */
private class UnlistableEntries : IdentityEntries by KeystoreEntries() {
    override fun aliases(): List<String> = error(PLANTED)
}

private object CatchSealer : Sealer {
    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() = Unit
}

/** A sealer whose `destroy()` throws [IllegalStateException] with the planted message, so a token wipe throws. */
private object DestroyThrowsSealer : Sealer by CatchSealer {
    override fun destroy(): Unit = error(PLANTED)
}

private const val PLANTED = "planted-secret-message-5c1f"

/**
 * T1.23e "Catch rule around the enrolment client" on the real `AndroidKeyStore` (instrumented: `DeviceKeys` opens
 * the Keystore when it is built): a `prepare`, a `send`, a result handling or a token wipe that throws gives the
 * failed state, one log line per caught throw with the type name only, no resend; a cancellation is rethrown; a
 * start-up marker read or `activeAlias()` that throws fails closed (token wiped, `Failed`).
 */
@RunWith(AndroidJUnit4::class)
class EnrolAttemptCatchInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "enrol-catch-" + UUID.randomUUID().toString().replace("-", "")
    private val dir = File(context.cacheDir, name).apply { mkdirs() }
    private val lines = CopyOnWriteArrayList<String>()
    private val idLog = IdentityLog { lines += it }
    private val log = EnrolAnswerLog { lines += it }
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val tokens = TokenStore(SealedFile(File(dir, "token.bin"), CatchSealer, idLog, "token"))
    private val trust = ServerTrustStore(SealedFile(File(dir, "trust.bin"), CatchSealer, idLog, "trust"), idLog)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val keys = DeviceKeys(KeyLevelPolicy { true }, idLog)
    private val port = SeamPort(EnrolClient(log))
    private val payload = EnrolmentPayload.Parsed(ORIGIN, HOST, CODE, listOf(PIN))

    @After
    fun cleanUp() {
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .forEach(keyStore::deleteEntry)
        tokens.wipe()
        File(dir, "trust.bin").delete()
        dir.delete()
        context.deleteSharedPreferences(name)
    }

    private fun created(): EnrolmentKey = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun attempt(
        revokePrefs: SharedPreferences = prefs,
        tokenStore: TokenStore = tokens,
        deviceKeys: DeviceKeys = keys,
        markerPrefs: SharedPreferences = prefs,
    ): EnrolAttempt {
        val wiring = RevokeWiring(revokePrefs, tokenStore, RevocationLog { })
        val stores = EnrolStores(deviceKeys, tokenStore, trust, wiring, MemoryStaged(), MemorySwapRecord())
        return EnrolAttempt(port, stores, EnrolMarker(markerPrefs, EnrolStartupGate()), log)
    }

    private fun issuedFor(key: EnrolmentKey): EnrolOutcome {
        val ca = HeldCertificate.Builder().certificateAuthority(0).build()
        val spki = keyStore.getCertificate(key.alias).publicKey
        val cert = HeldCertificate.Builder().keyPair(spki, keyStore.getKey(key.alias, null) as PrivateKey)
        val held = cert.signedBy(ca).build()
        val pem = held.certificatePem().replace("\n", "\\n")
        val body = """{"cert":"$pem","token":"throwaway-new-token","deviceId":"0123456789abcdef"}"""
        return EnrolOutcome.Answered(EnrolAnswer.of(OK, EnrolAnswerBody { body.toByteArray() }, log))
    }

    private fun assertOneTypeLine(
        line: String,
        type: String,
    ) {
        assertEquals("one line naming the type in $lines", listOf(line), lines.filter { type in it })
        assertTrue("the planted message is never logged: $lines", lines.none { PLANTED in it })
    }

    @Test
    fun aPrepareThatThrowsGivesFailedOneTypeLineNoMessageAndNoSend() {
        port.prepareFails = IllegalArgumentException(PLANTED)
        val key = created()
        assertEquals(EnrolResult.Failed, attempt().run(payload, key))
        assertOneTypeLine("enrol prepare failed error=IllegalArgumentException", "IllegalArgumentException")
        assertEquals("sends", 0, port.sends)
        assertFalse("the attempt's alias", keyStore.containsAlias(key.alias))
        assertNull("no marker", EnrolMarker(prefs).read())
    }

    @Test
    fun aSendThatThrowsGivesFailedTheAliasGoneAndTheMarkerCleared() {
        port.sendFails = IllegalArgumentException(PLANTED)
        val key = created()
        assertEquals(EnrolResult.Failed, attempt().run(payload, key))
        assertOneTypeLine("enrol send failed error=IllegalArgumentException", "IllegalArgumentException")
        assertTrue("the result line in $lines", lines.contains("enrol_result outcome=Failed"))
        assertEquals("one send, no resend", 1, port.sends)
        assertFalse("the attempt's alias", keyStore.containsAlias(key.alias))
        assertNull("marker cleared", EnrolMarker(prefs).read())
    }

    @Test
    fun aCancellationFromSendIsRethrown() {
        port.sendFails = CancellationException(PLANTED)
        val key = created()
        assertThrows(CancellationException::class.java) { attempt().run(payload, key) }
        assertEquals("no line for a cancellation", emptyList<String>(), lines.filter { "CancellationException" in it })
        assertEquals("the marker left for the next start", key.alias, EnrolMarker(prefs).read())
        assertTrue("the alias kept for the next start", keyStore.containsAlias(key.alias))
    }

    @Test
    fun aCancellationFromPrepareAbandonsThePendingAliasAndIsRethrown() {
        port.prepareFails = CancellationException(PLANTED)
        val key = created()
        assertThrows(CancellationException::class.java) { attempt().run(payload, key) }
        assertFalse("the pending alias abandoned", keyStore.containsAlias(key.alias))
        assertNull("no marker", EnrolMarker(prefs).read())
        assertEquals("sends", 0, port.sends)
    }

    @Test
    fun aCancellationAtTheCanaryOrTheFlagsClearIsRethrown() {
        val key = created()
        port.answer = issuedFor(key)
        assertThrows(CancellationException::class.java) { attempt(CancellingPrefs(prefs)).run(payload, key) }
        assertEquals("the marker left for the next start", key.alias, EnrolMarker(prefs).read())
        assertTrue("the pending alias left for the next start", keyStore.containsAlias(key.alias))
        WipePending(prefs).mark()
        val wiring = RevokeWiring(CancellingPrefs(prefs), tokens, RevocationLog { })
        assertThrows(CancellationException::class.java) { wiring.clearAfterNewEnrolment("a".repeat(SPKI_HEX)) }
        assertTrue("the pending flag kept", WipePending(prefs).isSet())
    }

    /** T1.376a: the swap overwrites the old token, never destroys it first: a throwing destroy is never reached. */
    @Test
    fun aTokenKeyWhoseDestroyThrowsIsNeverReachedTheSwapOverwritesTheToken() {
        val throwing = TokenStore(SealedFile(File(dir, "token-destroy.bin"), DestroyThrowsSealer, idLog, "token"))
        assertTrue(throwing.save(Token("throwaway-old-token")))
        val key = created()
        port.answer = issuedFor(key)
        assertTrue(attempt(tokenStore = throwing).run(payload, key) is EnrolResult.Stored)
        assertTrue("no throw logged: $lines", lines.none { "IllegalStateException" in it })
        assertTrue("the planted message is never logged: $lines", lines.none { PLANTED in it })
        assertTrue("the new token stored", throwing.load() is TokenLoad.Present)
        assertTrue("the new key installed", keyStore.containsAlias(key.alias))
        assertNull("marker cleared", EnrolMarker(prefs).read())
    }

    /** T1.376a R3-1: fail closed without touching the current identity: the token stays. */
    @Test
    fun aStartupMarkerReadThatThrowsFailsClosedAndKeepsTheToken() {
        assertTrue(tokens.save(Token("throwaway-old-token")))
        val result = attempt(markerPrefs = UnreadablePrefs(prefs)).startupCheck()
        assertEquals("never read as no marker", EnrolResult.Failed, result)
        assertOneTypeLine("enrol marker_read failed error=IllegalStateException", "IllegalStateException")
        assertTrue(lines.contains("enrol_startup outcome=Failed"))
        assertTrue("the token kept", tokens.load() is TokenLoad.Present)
        assertEquals("requests", 0, port.sends)
    }

    @Test
    fun aStartupActiveAliasThatThrowsGivesFailedAndKeepsTheToken() {
        assertTrue(tokens.save(Token("throwaway-old-token")))
        assertTrue(EnrolMarker(prefs).write("hermeslink-id-n5-left-marker"))
        val unreadable = DeviceKeys(KeyLevelPolicy { true }, idLog, UnlistableEntries())
        assertEquals(EnrolResult.Failed, attempt(deviceKeys = unreadable).startupCheck())
        assertOneTypeLine("enrol active_alias failed error=IllegalStateException", "IllegalStateException")
        assertTrue("the token kept", tokens.load() is TokenLoad.Present)
        assertNull("marker cleared", EnrolMarker(prefs).read())
        assertEquals("requests", 0, port.sends)
    }

    @Test
    fun aCanaryThatThrowsSecurityExceptionGivesFailedNoInstallTheAliasGoneAndTheOldTokenKept() {
        assertTrue(tokens.save(Token("throwaway-old-token")))
        val key = created()
        port.answer = issuedFor(key)
        assertEquals(EnrolResult.Failed, attempt(ThrowingPrefs(prefs)).run(payload, key))
        assertOneTypeLine("enrol handle failed error=SecurityException", "SecurityException")
        assertEquals("the old token kept", "throwaway-old-token", (tokens.load() as TokenLoad.Present).token.value)
        assertEquals("install calls", 0, lines.count { it.startsWith("identity install result=") })
        assertFalse("pending alias", keyStore.containsAlias(key.alias))
        assertNull("marker cleared", EnrolMarker(prefs).read())
    }

    private companion object {
        const val OK = 200
        const val HOST = "enrol.invalid"
        const val ORIGIN = "https://$HOST"
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val PIN = "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        const val SPKI_HEX = 64
    }
}
