// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.PrivateKey
import java.security.ProviderException
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

private const val DAY_MS = 24L * 60 * 60 * 1000
private const val OTHER_ALIAS = "hermeslink-qa-other-key"
private const val SMALL_SERIAL = 5L
private const val LARGE_SERIAL = 9L

/**
 * The real Keystore with scripted faults: a certificate read or a creation-date read that throws or gives null for
 * chosen aliases, a listing or a delete that throws, and an optional creation date given for every alias.
 */
private class ScriptedEntries(
    private val certificateFaults: Map<String, () -> Certificate?> = emptyMap(),
    private val createdOf: ((String) -> Date?)? = null,
    private val listError: (() -> Exception)? = null,
    private val deleteError: (() -> Exception)? = null,
) : IdentityEntries {
    private val real = KeystoreEntries()
    val certificateReads = mutableListOf<String>()

    override fun aliases(): List<String> {
        listError?.let { throw it() }
        return real.aliases()
    }

    override fun certificate(alias: String): Certificate? {
        certificateReads += alias
        certificateFaults[alias]?.let { return it() }
        return real.certificate(alias)
    }

    override fun created(alias: String): Date? = if (createdOf != null) createdOf.invoke(alias) else real.created(alias)

    override fun delete(alias: String) {
        deleteError?.let { throw it() }
        real.delete(alias)
    }
}

/** Unreadable, listing and delete faults around the choice of the installed identity on the real `AndroidKeyStore`. */
@RunWith(AndroidJUnit4::class)
class DeviceKeysUnreadableEdgeTest {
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
    private val providerError = { ProviderException("keystore") }
    private val storeError = { KeyStoreException("keystore") }
    private val errors = listOf(providerError, storeError)
    private val providerFault: () -> Certificate? = { throw ProviderException("keystore") }
    private val storeFault: () -> Certificate? = { throw KeyStoreException("keystore") }
    private val nullRead: () -> Certificate? = { null }
    private val now = System.currentTimeMillis()

    private fun ourAliases() =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    private fun keysOver(entries: IdentityEntries) = DeviceKeys(anyLevel, log, entries)

    private fun created(keys: DeviceKeys) = (keys.newEnrolmentKey() as KeyAttempt.Created).key.alias

    private fun cert(
        alias: String,
        notBefore: Long,
        serial: Long = 1,
    ): X509Certificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(alias).publicKey, keyStore.getKey(alias, null) as PrivateKey)
            .serialNumber(serial)
            .validityInterval(notBefore, notBefore + DAY_MS)
            .signedBy(ca)
            .build()
            .certificate

    /** Sets an installed chain directly, as a crash between `setKeyEntry` and the retire loop of `install` does. */
    private fun installDirectly(
        alias: String,
        notBefore: Long,
        serial: Long = 1,
    ) = keyStore.setKeyEntry(alias, keyStore.getKey(alias, null), null, arrayOf(cert(alias, notBefore, serial)))

    private fun installed(keys: DeviceKeys): String {
        val alias = created(keys)
        assertEquals(InstallResult.INSTALLED, keys.install(alias, cert(alias, now).encoded))
        return alias
    }

    @After
    fun deleteTestKeys() {
        (ourAliases() + OTHER_ALIAS).forEach(keyStore::deleteEntry)
    }

    @Test
    fun twoUnreadableAliasesMakeActiveAliasNullAndDeleteNothingWhateverTheirKindOrError() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        val pending = created(keys)
        installDirectly(old, now - DAY_MS)
        installDirectly(new, now - DAY_MS / 2)
        val bothInstalled = ScriptedEntries(certificateFaults = mapOf(old to providerFault, new to storeFault))
        assertNull(keysOver(bothInstalled).activeAlias())
        val newAndPending = ScriptedEntries(certificateFaults = mapOf(new to providerFault, pending to storeFault))
        assertNull(keysOver(newAndPending).activeAlias())
        val throwAndNull = ScriptedEntries(certificateFaults = mapOf(old to providerFault, new to nullRead))
        assertNull(keysOver(throwAndNull).activeAlias())
        assertEquals(setOf(old, new, pending), ourAliases())
        val deletes = lines.filter { it.startsWith("identity retire") || it.startsWith("identity abandon") }
        assertTrue(deletes.toString(), deletes.isEmpty())
        assertEquals(new, keys.activeAlias())
        assertEquals(setOf(new, pending), ourAliases())
    }

    @Test
    fun aListingThatThrowsInActiveAliasAfterASuccessfulInstallGivesNullAndKeepsTheIdentity() {
        val keys = DeviceKeys(anyLevel, log)
        val installed = installed(keys)
        for (error in errors) {
            lines.clear()
            assertNull(keysOver(ScriptedEntries(listError = error)).activeAlias())
            val expected = "identity list failed error=${error().javaClass.simpleName}"
            assertEquals(listOf(expected), lines.filter { "failed" in it })
            assertEquals(setOf(installed), ourAliases())
        }
        assertEquals(installed, keys.activeAlias())
    }

    @Test
    fun equalNotBeforeAndCreationDateKeepTheLargerSerialInEveryInsertionOrder() {
        val creationDates = listOf<(String) -> Date?>({ Date(now - DAY_MS) }, { null })
        val cases =
            creationDates.flatMap { createdOf ->
                listOf(true, false).flatMap { largerFirst ->
                    listOf(true, false).map { insertLargerFirst -> Triple(createdOf, largerFirst, insertLargerFirst) }
                }
            }
        for ((createdOf, largerFirst, insertLargerFirst) in cases) {
            assertLargerSerialWins(createdOf, largerFirst, insertLargerFirst)
        }
    }

    private fun assertLargerSerialWins(
        createdOf: (String) -> Date?,
        largerFirst: Boolean,
        insertLargerFirst: Boolean,
    ) {
        val notBefore = now - DAY_MS
        val keys = DeviceKeys(anyLevel, log)
        val first = created(keys)
        val second = created(keys)
        val (larger, smaller) = if (largerFirst) first to second else second to first
        val order = if (insertLargerFirst) listOf(larger, smaller) else listOf(smaller, larger)
        order.forEach { installDirectly(it, notBefore, if (it == larger) LARGE_SERIAL else SMALL_SERIAL) }
        val label = "largerFirst=$largerFirst insertLargerFirst=$insertLargerFirst"
        assertEquals(label, larger, keysOver(ScriptedEntries(createdOf = createdOf)).activeAlias())
        assertEquals(label, setOf(larger), ourAliases())
        assertEquals(label, larger, keys.activeAlias())
        keyStore.deleteEntry(larger)
    }

    @Test
    fun abandonDuringAFailedListingDeletesAPendingAttemptAndKeepsTheInstalledIdentity() {
        val keys = DeviceKeys(anyLevel, log)
        val installed = installed(keys)
        val pending = created(keys)
        for (error in errors) {
            keysOver(ScriptedEntries(listError = error)).abandon(installed)
            assertEquals(setOf(installed, pending), ourAliases())
        }
        keysOver(ScriptedEntries(listError = providerError)).abandon(pending)
        assertEquals(setOf(installed), ourAliases())
        assertTrue(lines.toString(), lines.none { "list failed" in it })
        assertEquals(installed, keys.activeAlias())
    }

    @Test
    fun anAbandonDeleteThatThrowsLogsOneLineKeepsTheAttemptAndTheNextAbandonDeletesIt() {
        val keys = DeviceKeys(anyLevel, log)
        val pending = created(keys)
        for (error in errors) {
            lines.clear()
            keysOver(ScriptedEntries(deleteError = error)).abandon(pending)
            assertEquals(setOf(pending), ourAliases())
            val expected = "identity abandon error=${error().javaClass.simpleName}"
            assertEquals(listOf(expected), lines.filter { "abandon" in it })
        }
        keys.abandon(pending)
        assertEquals(emptySet<String>(), ourAliases())
    }

    @Test
    fun aRetireDeleteThatThrowsInActiveAliasStillGivesTheNewestAndTheNextCallRetiresTheStaleOne() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        installDirectly(old, now - DAY_MS)
        installDirectly(new, now - DAY_MS / 2)
        for (error in errors) {
            lines.clear()
            assertEquals(new, keysOver(ScriptedEntries(deleteError = error)).activeAlias())
            assertEquals(setOf(old, new), ourAliases())
            val expected = "identity retire failed error=${error().javaClass.simpleName}"
            assertEquals(listOf(expected), lines.filter { "failed" in it })
        }
        assertEquals(new, keys.activeAlias())
        assertEquals(setOf(new), ourAliases())
    }

    @Test
    fun anInstallRetiresUnreadableLeftoversWithoutReadingThem() {
        val keys = DeviceKeys(anyLevel, log)
        val installedLeftover = created(keys)
        val pendingLeftover = created(keys)
        val nullLeftover = created(keys)
        val new = created(keys)
        installDirectly(installedLeftover, now - DAY_MS)
        val faults = mapOf(installedLeftover to providerFault, pendingLeftover to storeFault, nullLeftover to nullRead)
        val enrolling = keysOver(ScriptedEntries(certificateFaults = faults))
        assertNull(enrolling.activeAlias())
        assertEquals(InstallResult.INSTALLED, enrolling.install(new, cert(new, now).encoded))
        assertEquals(setOf(new), ourAliases())
        assertEquals(new, keys.activeAlias())
    }

    @Test
    fun anUnreadableCreationDateMakesTheAliasUnknownAndKeepsEverything() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        installDirectly(old, now - DAY_MS)
        installDirectly(new, now - DAY_MS / 2)
        val createdAtOnce = ScriptedEntries(createdOf = { if (it == new) throw ProviderException("created") else null })
        assertNull(keysOver(createdAtOnce).activeAlias())
        assertEquals(setOf(old, new), ourAliases())
        assertTrue(lines.toString(), lines.contains("identity read failed error=ProviderException"))
        assertEquals(new, keys.activeAlias())
    }

    @Test
    fun aKeyOutsideTheIdentityPrefixIsNeitherReadNorDeletedAndNeverBlocksTheIdentity() {
        val keys = DeviceKeys(anyLevel, log)
        val installed = installed(keys)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec
                    .Builder(OTHER_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            generateKeyPair()
        }
        val entries = ScriptedEntries(certificateFaults = mapOf(OTHER_ALIAS to providerFault))
        assertEquals(installed, keysOver(entries).activeAlias())
        assertTrue(entries.certificateReads.toString(), OTHER_ALIAS !in entries.certificateReads)
        assertTrue(keyStore.containsAlias(OTHER_ALIAS))
    }
}
