// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.InstallResult
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.PrivateKey
import java.util.concurrent.CopyOnWriteArrayList

private const val DEVICE_ID = "0123456789abcdef"
private const val PREFS = "enrol-result-test"
private const val TOKEN = "throwaway-test-token"
private const val ORIGIN = "https://example.com"
private val PINS = listOf("sha256/" + "A".repeat(43) + "=", "sha256/" + "B".repeat(42) + "A=")

/** A sealer that records each write (seal) and can be told to throw; the bytes are kept as they are. */
private class RecordingSealer(
    private val fails: Boolean = false,
) : Sealer {
    var seals = 0

    override fun seal(plain: ByteArray): ByteArray {
        seals++
        if (fails) throw GeneralSecurityException("planted seal failure")
        return plain.copyOf()
    }

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() = Unit
}

/** The T1.23e install order on the real `AndroidKeyStore`: SAT-PL-46, "Install last" and the trust record. */
@RunWith(AndroidJUnit4::class)
class EnrolResultInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "enrol-result-test")
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lines = CopyOnWriteArrayList<String>()
    private val idLog = IdentityLog { lines += it }
    private val log = EnrolAnswerLog { lines += it }
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val keys = DeviceKeys(KeyLevelPolicy { true }, idLog)
    private val ca =
        HeldCertificate
            .Builder()
            .certificateAuthority(0)
            .ecdsa256()
            .build()

    private fun installs() = lines.count { it.startsWith("identity install result=") }

    private fun created(): EnrolmentKey = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun tokens(sealer: Sealer) = TokenStore(SealedFile(File(dir, "token.bin"), sealer, idLog, "token"))

    private fun revoke(tokens: TokenStore) = RevokeWiring(prefs, tokens, RevocationLog { })

    private fun handler(
        tokens: TokenStore,
        trust: ServerTrustStore,
    ) = EnrolResultHandler(EnrolStores(keys, tokens, trust, revoke(tokens), MemoryStaged(), MemorySwapRecord()), log)

    private fun trust(sealer: Sealer) =
        ServerTrustStore(SealedFile(File(dir, "trust.bin"), sealer, idLog, "trust"), idLog)

    private fun certFor(key: EnrolmentKey): HeldCertificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(key.alias).publicKey, keyStore.getKey(key.alias, null) as PrivateKey)
            .signedBy(ca)
            .build()

    private fun issued(cert: HeldCertificate): EnrolOutcome {
        val pem = cert.certificatePem().replace("\n", "\\n")
        val body = """{"cert":"$pem","token":"$TOKEN","deviceId":"$DEVICE_ID"}"""
        return EnrolOutcome.Answered(EnrolAnswer.of(200, EnrolAnswerBody { body.toByteArray() }, log))
    }

    private fun payload(pins: List<String> = PINS) = EnrolmentPayload.Parsed(ORIGIN, "example.com", "code", pins)

    @After
    fun deleteTestState() {
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .forEach(keyStore::deleteEntry)
        File(dir, "token.bin").delete()
        File(dir, "trust.bin").delete()
        dir.delete()
        context.deleteSharedPreferences(PREFS)
    }

    @Test
    fun anIssuedAnswerStoresTokenAndTrustThenInstallsTheIdentity() {
        val tokenSealer = RecordingSealer()
        val key = created()
        val handler = handler(tokens(tokenSealer), trust(RecordingSealer()))
        assertEquals(EnrolResult.Stored(DEVICE_ID), handler.handle(payload(), key, issued(certFor(key))))
        assertEquals(key.alias, keys.activeAlias())
        assertEquals(TOKEN, (tokens(tokenSealer).load() as TokenLoad.Present).token.value)
        val saved = trust(RecordingSealer()).load() as TrustLoad.Trusted
        assertEquals(ORIGIN, saved.origin)
        assertEquals(PINS, saved.pins)
        assertTrue(lines.none { TOKEN in it })
    }

    @Test
    fun satPl46CertificateForAnotherKeyFailsBeforeAnyStoreWrite() {
        val tokenSealer = RecordingSealer()
        val trustSealer = RecordingSealer()
        val key = created()
        val other = HeldCertificate.Builder().signedBy(ca).build()
        val handler = handler(tokens(tokenSealer), trust(trustSealer))
        assertEquals(EnrolResult.Failed, handler.handle(payload(), key, issued(other)))
        assertEquals("token saves", 0, tokenSealer.seals)
        assertEquals("trust saves", 0, trustSealer.seals)
        assertFalse("pending alias", keyStore.containsAlias(key.alias))
        assertEquals(null, keys.activeAlias())
        assertEquals(TokenLoad.Missing, tokens(tokenSealer).load())
        assertEquals(TrustLoad.Missing, trust(trustSealer).load())
    }

    @Test
    fun installLastReEnrolmentWhoseTokenSaveFailsKeepsTheOldIdentity() {
        val old = created()
        assertEquals(InstallResult.INSTALLED, keys.install(old.alias, certFor(old).certificate.encoded))
        val key = created()
        val installsBefore = installs()
        val handler = handler(tokens(RecordingSealer(fails = true)), trust(RecordingSealer()))
        assertEquals(EnrolResult.Failed, handler.handle(payload(), key, issued(certFor(key))))
        assertTrue("T1.376a: the pending key kept for the committed swap", keyStore.containsAlias(key.alias))
        assertEquals(old.alias, keys.activeAlias())
        assertEquals("install calls", installsBefore, installs())
    }

    @Test
    fun trustRecordThatCannotBeBuiltFailsBeforeInstallAndLeavesNoToken() {
        val tokenSealer = RecordingSealer()
        val key = created()
        val handler = handler(tokens(tokenSealer), trust(RecordingSealer()))
        assertEquals(EnrolResult.Failed, handler.handle(payload(pins = emptyList()), key, issued(certFor(key))))
        assertEquals("install calls", 0, installs())
        assertFalse("pending alias", keyStore.containsAlias(key.alias))
        assertEquals(TokenLoad.Missing, tokens(tokenSealer).load())
    }
}
