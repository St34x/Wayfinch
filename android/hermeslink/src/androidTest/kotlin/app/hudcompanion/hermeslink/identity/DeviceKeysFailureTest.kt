// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.PrivateKey
import java.security.ProviderException
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Date

private const val DAY_MS = 24L * 60 * 60 * 1000

/** The real Keystore with a listing, a read or a delete that throws (T1.321: security N-13, review N-r2-2). */
private class FaultyEntries(
    private val readError: (() -> Exception)? = null,
    private val deleteError: (() -> Exception)? = null,
    private val listError: (() -> Exception)? = null,
) : IdentityEntries {
    private val real = KeystoreEntries()

    override fun aliases(): List<String> {
        listError?.let { throw it() }
        return real.aliases()
    }

    override fun certificate(alias: String): Certificate? {
        readError?.let { throw it() }
        return real.certificate(alias)
    }

    override fun created(alias: String): Date? = real.created(alias)

    override fun delete(alias: String) {
        deleteError?.let { throw it() }
        real.delete(alias)
    }
}

/** The real Keystore, except that the certificate of [alias] reads as [read] gives (a throw or null). */
private class OneAliasEntries(
    private val alias: String,
    private val read: () -> Certificate?,
) : IdentityEntries {
    private val real = KeystoreEntries()

    override fun aliases(): List<String> = real.aliases()

    override fun certificate(alias: String): Certificate? = if (alias == this.alias) read() else real.certificate(alias)

    override fun created(alias: String): Date? = real.created(alias)

    override fun delete(alias: String) = real.delete(alias)
}

/** Keystore reads and deletes of [DeviceKeys] that throw: never an exception to the caller, never a lost identity. */
@RunWith(AndroidJUnit4::class)
class DeviceKeysFailureTest {
    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val anyLevel = KeyLevelPolicy { true }
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val ca =
        HeldCertificate
            .Builder()
            .certificateAuthority(0)
            .ecdsa256()
            .build()

    /** What the `AndroidKeyStore` throws: a runtime `ProviderException` and a checked `KeyStoreException`. */
    private val errors = listOf({ ProviderException("keystore") }, { KeyStoreException("keystore") })

    private fun ourAliases() =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    private fun created(keys: DeviceKeys) = (keys.newEnrolmentKey() as KeyAttempt.Created).key.alias

    private fun cert(
        alias: String,
        notBefore: Long,
    ): X509Certificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(alias).publicKey, keyStore.getKey(alias, null) as PrivateKey)
            .validityInterval(notBefore, notBefore + DAY_MS)
            .signedBy(ca)
            .build()
            .certificate

    /** Sets an installed chain directly, as a crash between `setKeyEntry` and the retire loop of `install` does. */
    private fun installDirectly(
        alias: String,
        notBefore: Long,
    ) = keyStore.setKeyEntry(alias, keyStore.getKey(alias, null), null, arrayOf(cert(alias, notBefore)))

    @After
    fun deleteTestKeys() {
        ourAliases().forEach(keyStore::deleteEntry)
    }

    @Test
    fun aCertificateReadThatThrowsKeepsEveryAliasInAbandonAndActiveAlias() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        val pending = created(keys)
        val now = System.currentTimeMillis()
        // A crash between setKeyEntry and the retire loop: two installed chains, plus one pending attempt.
        installDirectly(old, now - DAY_MS)
        installDirectly(new, now - DAY_MS / 2)
        val all = setOf(old, new, pending)
        for (error in errors) {
            val unreadable = DeviceKeys(anyLevel, log, FaultyEntries(readError = error))
            all.forEach(unreadable::abandon)
            assertEquals(all, ourAliases())
            assertNull(unreadable.activeAlias())
            assertEquals(all, ourAliases())
        }
        assertTrue(lines.toString(), lines.contains("identity read failed error=ProviderException"))
        assertTrue(lines.toString(), lines.contains("identity read failed error=KeyStoreException"))
        assertEquals(new, keys.activeAlias())
    }

    @Test
    fun anUnreadableNewerIdentityMakesActiveAliasNullAndNeverFallsBackToTheOlderOne() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        val now = System.currentTimeMillis()
        installDirectly(old, now - 2 * DAY_MS)
        installDirectly(new, now - DAY_MS)
        for (error in errors) {
            val newUnreadable = DeviceKeys(anyLevel, log, OneAliasEntries(new) { throw error() })
            assertNull(newUnreadable.activeAlias())
            assertEquals(setOf(old, new), ourAliases())
        }
        assertEquals(new, DeviceKeys(anyLevel, log).activeAlias())
        assertEquals(setOf(new), ourAliases())
    }

    @Test
    fun aNullCertificateIsUnknownAbandonKeepsTheAliasAndActiveAliasIsNull() {
        val keys = DeviceKeys(anyLevel, log)
        val installed = created(keys)
        val chain = cert(installed, System.currentTimeMillis()).encoded
        assertEquals(InstallResult.INSTALLED, keys.install(installed, chain))
        val nullRead = DeviceKeys(anyLevel, log, OneAliasEntries(installed) { null })
        nullRead.abandon(installed)
        assertEquals(setOf(installed), ourAliases())
        assertNull(nullRead.activeAlias())
        assertEquals(setOf(installed), ourAliases())
        assertEquals(installed, keys.activeAlias())
    }

    @Test
    fun aListingThatThrowsAfterTheCommitNeverEscapesInstallAndTheNextActiveAliasRetires() {
        val keys = DeviceKeys(anyLevel, log)
        val now = System.currentTimeMillis()
        for (error in errors) {
            val old = created(keys)
            assertEquals(InstallResult.INSTALLED, keys.install(old, cert(old, now - DAY_MS).encoded))
            lines.clear()
            val unlisted = DeviceKeys(anyLevel, log, FaultyEntries(listError = error))
            val new = created(unlisted)
            assertEquals(InstallResult.INSTALLED, unlisted.install(new, cert(new, now - DAY_MS / 2).encoded))
            val name = error().javaClass.simpleName
            assertEquals(listOf("identity list failed error=$name"), lines.filter { "list failed" in it })
            assertEquals(setOf(old, new), ourAliases())
            assertNull(unlisted.activeAlias())
            assertEquals(new, keys.activeAlias())
            assertEquals(setOf(new), ourAliases())
            keyStore.deleteEntry(new)
        }
    }

    @Test
    fun aRetireDeleteThatThrowsNeverEscapesInstallAndTheNextActiveAliasRetries() {
        val now = System.currentTimeMillis()
        for (error in errors) {
            lines.clear()
            val failing = DeviceKeys(anyLevel, log, FaultyEntries(deleteError = error))
            val old = created(failing)
            assertEquals(InstallResult.INSTALLED, failing.install(old, cert(old, now - DAY_MS).encoded))
            val new = created(failing)
            assertEquals(InstallResult.INSTALLED, failing.install(new, cert(new, now - DAY_MS / 2).encoded))
            val retireFailed = lines.filter { it.startsWith("identity retire failed") }
            assertEquals(listOf("identity retire failed error=${error().javaClass.simpleName}"), retireFailed)
            assertTrue(lines.toString(), lines.none { it.startsWith("identity abandon") })
            assertEquals(setOf(old, new), ourAliases())
            assertEquals(new, DeviceKeys(anyLevel, log).activeAlias())
            assertEquals(setOf(new), ourAliases())
            assertTrue(lines.toString(), lines.contains("identity retired stale"))
            keyStore.deleteEntry(new)
        }
    }
}
