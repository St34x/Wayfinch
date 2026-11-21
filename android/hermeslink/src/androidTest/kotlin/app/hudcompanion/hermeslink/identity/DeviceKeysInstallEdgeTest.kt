// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.security.auth.x500.X500Principal

private const val DAY_MS = 24L * 60 * 60 * 1000
private const val TIE_A = "hermeslink-id-tie-a"
private const val TIE_B = "hermeslink-id-tie-b"
private const val CREATION_GAP_MS = 20L

/** Edge cases of `install`, `abandon` and the choice of the installed identity on the real `AndroidKeyStore`. */
@RunWith(AndroidJUnit4::class)
class DeviceKeysInstallEdgeTest {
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

    private fun ourAliases() =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    private fun created(keys: DeviceKeys) = (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun privateKey(alias: String) = keyStore.getKey(alias, null) as PrivateKey

    private fun publicKey(spki: ByteArray) = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))

    private fun certFor(key: EnrolmentKey): ByteArray = certFor(key.alias, System.currentTimeMillis()).encoded

    private fun certFor(
        alias: String,
        notBefore: Long,
    ): X509Certificate =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(alias).publicKey, privateKey(alias))
            .validityInterval(notBefore, notBefore + DAY_MS)
            .signedBy(ca)
            .build()
            .certificate

    /** Sets an installed chain directly, as a crash between `setKeyEntry` and the retire loop of `install` does. */
    private fun installDirectly(
        alias: String,
        notBefore: Long,
    ) = keyStore.setKeyEntry(alias, privateKey(alias), null, arrayOf(certFor(alias, notBefore)))

    @After
    fun deleteTestKeys() {
        ourAliases().forEach(keyStore::deleteEntry)
    }

    @Test
    fun sat23ACertificateWithThePendingSubjectIsRefusedAndNothingChanges() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        assertEquals(InstallResult.INSTALLED, keys.install(old.alias, certFor(old)))
        val oldCert = keyStore.getCertificate(old.alias).encoded
        val pending = created(keys)
        val pendingCert = keyStore.getCertificate(pending.alias).encoded
        val reserved =
            HeldCertificate
                .Builder()
                .keyPair(publicKey(pending.spkiDer()), privateKey(pending.alias))
                .commonName("hermeslink pending enrolment")
                .signedBy(ca)
                .build()
                .certificate
        assertEquals(X500Principal("CN=hermeslink pending enrolment"), reserved.subjectX500Principal)
        assertEquals(InstallResult.PENDING_SUBJECT, keys.install(pending.alias, reserved.encoded))
        assertArrayEquals(pendingCert, keyStore.getCertificate(pending.alias).encoded)
        assertArrayEquals(oldCert, keyStore.getCertificate(old.alias).encoded)
        assertEquals(old.alias, keys.activeAlias())
        assertEquals(setOf(old.alias, pending.alias), ourAliases())
        keys.abandon(pending.alias)
        assertEquals(setOf(old.alias), ourAliases())
    }

    @Test
    fun abandonDeletesOnlyAPendingAttemptNeverTheInstalledIdentity() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        assertEquals(InstallResult.INSTALLED, keys.install(old.alias, certFor(old)))
        val pending = created(keys)
        keys.abandon(old.alias)
        keys.abandon(pending.alias)
        assertEquals(old.alias, keys.activeAlias())
        assertEquals(setOf(old.alias), ourAliases())
        assertEquals(InstallResult.NO_SUCH_KEY, keys.install("hermeslink-token-key", certFor(old)))
    }

    @Test
    fun sat23TwoInstalledIdentitiesLeftByACrashResolveToTheNewestCertificate() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        val new = created(keys)
        val now = System.currentTimeMillis()
        installDirectly(new.alias, now - DAY_MS / 2)
        installDirectly(old.alias, now - DAY_MS)
        assertEquals(new.alias, keys.activeAlias())
        assertEquals(setOf(new.alias), ourAliases())
        assertEquals(new.alias, DeviceKeys(anyLevel, log).activeAlias())
    }

    @Test
    fun aLaterNotBeforeOutranksALaterCreationDateInBothCreationOrders() {
        val now = System.currentTimeMillis()
        for (order in listOf(listOf(TIE_A, TIE_B), listOf(TIE_B, TIE_A))) {
            generateInOrder(order)
            val (earlier, later) = order
            // The earlier-created alias carries the later notBefore.
            installDirectly(earlier, now - DAY_MS / 2)
            installDirectly(later, now - DAY_MS)
            assertEquals("creation order $order", earlier, DeviceKeys(anyLevel, log).activeAlias())
            assertEquals(setOf(earlier), ourAliases())
            assertEquals(earlier, DeviceKeys(anyLevel, log).activeAlias())
            keyStore.deleteEntry(earlier)
        }
    }

    @Test
    fun sat23EqualNotBeforeKeepsTheLaterCreatedAliasInBothCreationOrders() {
        val notBefore = System.currentTimeMillis() - DAY_MS
        for (order in listOf(listOf(TIE_A, TIE_B), listOf(TIE_B, TIE_A))) {
            generateInOrder(order)
            val (_, later) = order
            // Two installed chains with the same notBefore (and serial), set in the reverse creation order.
            order.reversed().forEach { installDirectly(it, notBefore) }
            assertEquals("creation order $order", later, DeviceKeys(anyLevel, log).activeAlias())
            assertEquals(setOf(later), ourAliases())
            assertEquals(later, DeviceKeys(anyLevel, log).activeAlias())
            keyStore.deleteEntry(later)
        }
    }

    /** Creates a plain key for each alias, in [order], with distinct Keystore creation dates. */
    private fun generateInOrder(order: List<String>) {
        order.forEach {
            generate(it)
            Thread.sleep(CREATION_GAP_MS)
        }
        val (earlier, later) = order
        assertTrue("creation dates $order", keyStore.getCreationDate(earlier) < keyStore.getCreationDate(later))
    }

    private fun generate(alias: String) {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec
                    .Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            generateKeyPair()
        }
    }
}
