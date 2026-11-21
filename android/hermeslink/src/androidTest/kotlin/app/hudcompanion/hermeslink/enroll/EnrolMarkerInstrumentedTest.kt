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
import app.hudcompanion.hermeslink.identity.InstallResult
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
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import okhttp3.mockwebserver.MockResponse
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.PrivateKey
import java.security.cert.Certificate
import java.time.Duration
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** The real Keystore; while [failing] every certificate read throws (the `IdentityEntries` read seam of T1.321). */
private class FlakyEntries : IdentityEntries {
    private val real = KeystoreEntries()
    var failing = false

    override fun aliases(): List<String> = real.aliases()

    override fun certificate(alias: String): Certificate? {
        if (failing) throw KeyStoreException("planted read failure")
        return real.certificate(alias)
    }

    override fun created(alias: String): Date? = real.created(alias)

    override fun delete(alias: String) = real.delete(alias)
}

/** Preferences whose `commit()` returns false and writes nothing. */
private class RefusingPrefs(
    private val inner: SharedPreferences,
) : SharedPreferences by inner {
    override fun edit(): SharedPreferences.Editor = Refusing(inner.edit())

    private class Refusing(
        editor: SharedPreferences.Editor,
    ) : SharedPreferences.Editor by editor {
        override fun putString(
            key: String,
            value: String?,
        ): SharedPreferences.Editor = this

        override fun remove(key: String): SharedPreferences.Editor = this

        override fun commit(): Boolean = false
    }
}

/** Preferences that pass through and record each string value written ([written]). */
private class RecordingPrefs(
    private val inner: SharedPreferences,
) : SharedPreferences by inner {
    val written = CopyOnWriteArrayList<String?>()

    override fun edit(): SharedPreferences.Editor = Recording(inner.edit())

    private inner class Recording(
        private val editor: SharedPreferences.Editor,
    ) : SharedPreferences.Editor by editor {
        override fun putString(
            key: String,
            value: String?,
        ): SharedPreferences.Editor {
            written += value
            editor.putString(key, value)
            return this
        }
    }
}

/** A pass-through sealer; while [destroyFails] its key destroy throws, so `TokenStore.wipe()` returns false. */
private class MarkerSealer : Sealer {
    var destroyFails = false

    override fun seal(plain: ByteArray): ByteArray = plain.copyOf()

    override fun open(sealed: ByteArray): ByteArray = sealed.copyOf()

    override fun destroy() {
        if (destroyFails) throw GeneralSecurityException("planted destroy failure")
    }
}

/**
 * T1.23h: the in-flight marker, the attempt runner and the start-up marker check on the real `AndroidKeyStore` and
 * real preferences, against HTTPS MockWebServer (request counts). A new [EnrolAttempt] over the same storage stands
 * for the restarted process.
 */
@RunWith(AndroidJUnit4::class)
class EnrolMarkerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val name = "enrol-marker-$run"
    private val dir = File(context.cacheDir, name).apply { mkdirs() }
    private val lines = CopyOnWriteArrayList<String>()
    private val idLog = IdentityLog { lines += it }
    private val log = EnrolAnswerLog { lines += it }
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val sealer = MarkerSealer()
    private val tokens = TokenStore(SealedFile(File(dir, "token.bin"), sealer, idLog, "token"))
    private val trust = ServerTrustStore(SealedFile(File(dir, "trust.bin"), MarkerSealer(), idLog, "trust"), idLog)
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val entries = FlakyEntries()
    private val keys = DeviceKeys(KeyLevelPolicy { true }, idLog, entries)
    private val ca = HeldCertificate.Builder().certificateAuthority(0).build()
    private val fx = DeviceTlsFixture().apply { serve() }

    @After
    fun cleanUp() {
        sealer.destroyFails = false
        fx.server.shutdown()
        ours().forEach(keyStore::deleteEntry)
        tokens.wipe()
        File(dir, "trust.bin").delete()
        dir.delete()
        context.deleteSharedPreferences(name)
    }

    private fun ours(): Set<String> {
        val all = keyStore.aliases().toList()
        return all.filter { it.startsWith("hermeslink-id-") }.toSet()
    }

    private fun created(): EnrolmentKey = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun installed(): EnrolmentKey {
        val key = created()
        val cert =
            HeldCertificate
                .Builder()
                .keyPair(keyStore.getCertificate(key.alias).publicKey, keyStore.getKey(key.alias, null) as PrivateKey)
                .signedBy(ca)
                .build()
        assertEquals(InstallResult.INSTALLED, keys.install(key.alias, cert.certificate.encoded))
        return key
    }

    /** A runner as the process builds it at each start: new objects over the same preferences and Keystore. */
    private fun attempt(markerPrefs: SharedPreferences = prefs): EnrolAttempt {
        val stores =
            EnrolStores(
                keys,
                tokens,
                trust,
                RevokeWiring(prefs, tokens, RevocationLog { }),
                MemoryStaged(),
                MemorySwapRecord(),
            )
        val client = EnrolClient(log, fx.clientTrust.trustManager, EnrolClient.ENROL_WAIT)
        return EnrolAttempt(client, stores, EnrolMarker(markerPrefs, EnrolStartupGate()), log)
    }

    private fun payload(): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(fx.origin(), DeviceTlsFixture.HOST, CODE, listOf(fx.rootPin()))

    @Test
    fun satPl45KillDuringTheWaitGivesFailedAtTheNextStartNoRequestAndTheAliasDeleted() {
        val key = created()
        assertTrue("marker written before the send", EnrolMarker(prefs).write(key.alias))
        // the process dies here, during the wait; the next start builds a new runner over the same storage
        assertEquals(EnrolResult.Failed, attempt().startupCheck())
        assertEquals("requests", 0, fx.server.requestCount)
        assertFalse("the attempt's alias", keyStore.containsAlias(key.alias))
        assertNull("marker cleared", EnrolMarker(prefs).read())
        assertNull("a later start", attempt().startupCheck())
    }

    @Test
    fun nullActiveAliasIsNotNeverEnrolledNoRequestNoNewKeyEveryAliasKept() {
        val old = installed()
        val key = created()
        assertTrue(EnrolMarker(prefs).write(key.alias))
        val before = ours()
        entries.failing = true
        assertNull("activeAlias with every read failing", keys.activeAlias())
        assertEquals(EnrolResult.Failed, attempt().startupCheck())
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals("every alias kept, no new key", before, ours())
        entries.failing = false
        assertNull("the next start with working reads", attempt().startupCheck())
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals(setOf(old.alias, key.alias), ours())
    }

    @Test
    fun successBeforeTheKillGivesStoredMarkerClearedAndNoAbandon() {
        val key = installed()
        assertTrue(EnrolMarker(prefs).write(key.alias))
        assertEquals(EnrolResult.Stored(EnrolAttempt.UNKNOWN_DEVICE_ID), attempt().startupCheck())
        assertNull("marker cleared", EnrolMarker(prefs).read())
        assertEquals("the identity kept", key.alias, keys.activeAlias())
        assertEquals("requests", 0, fx.server.requestCount)
    }

    @Test
    fun aMarkerWriteThatFailsSendsNothingGivesNotUsableAndTheAliasGone() {
        fx.server.enqueue(MockResponse().setResponseCode(UNAVAILABLE))
        val key = created()
        assertEquals(EnrolResult.NotUsable, attempt(RefusingPrefs(prefs)).run(payload(), key))
        assertEquals("requests", 0, fx.server.requestCount)
        assertFalse("the attempt's alias", keyStore.containsAlias(key.alias))
    }

    /**
     * T1.376a R3-1: the old identity installed, a stored token and the marker of a newer key (a kill during the
     * wait): the next start abandons the newer key and keeps the token; nothing current is written before a commit.
     */
    @Test
    fun aKillOfAReEnrolmentKeepsTheStoredTokenAtTheNextStart() {
        val old = installed()
        val key = created()
        assertTrue(tokens.save(Token(TOKEN)))
        assertTrue(EnrolMarker(prefs).write(key.alias))
        assertEquals(EnrolResult.Failed, attempt().startupCheck())
        assertTrue("the token kept", tokens.load() is TokenLoad.Present)
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals("only the old identity kept", setOf(old.alias), ours())
        assertNull("marker cleared", EnrolMarker(prefs).read())
    }

    /** T1.376a: the start-up check never destroys the token, so a failing destroy changes nothing. */
    @Test
    fun aStartupCheckNeverDestroysTheTokenAndClearsTheMarker() {
        val old = installed()
        val key = created()
        assertTrue(tokens.save(Token(TOKEN)))
        assertTrue(EnrolMarker(prefs).write(key.alias))
        sealer.destroyFails = true
        assertEquals(EnrolResult.Failed, attempt().startupCheck())
        assertNull("marker cleared", EnrolMarker(prefs).read())
        assertFalse("no wipe tried", lines.contains("startup wipe failed"))
        assertTrue("the token kept", tokens.load() is TokenLoad.Present)
        assertEquals("requests", 0, fx.server.requestCount)
        assertEquals("only the old identity kept", setOf(old.alias), ours())
    }

    @Test
    fun aRunToTheEndWritesTheAttemptsAliasAndClearsTheMarker() {
        fx.server.enqueue(MockResponse().setResponseCode(UNAVAILABLE))
        val key = created()
        val recording = RecordingPrefs(prefs)
        // T1.389: a 503 without Retry-After is Busy with a zero wait (E31a), no longer Failed.
        assertEquals(EnrolResult.Busy(Duration.ZERO), attempt(recording).run(payload(), key))
        assertEquals("requests", 1, fx.server.requestCount)
        assertEquals("the marker held the attempt's alias", listOf(key.alias), recording.written)
        assertNull("marker cleared", EnrolMarker(prefs).read())
    }

    private companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val UNAVAILABLE = 503
        const val TOKEN = "throwaway-token"
    }
}
