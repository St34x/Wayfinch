// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.protocol.enroll.proofBytes
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

private const val DAY_MS = 24L * 60 * 60 * 1000

/** SAT-PL-20..23 on the emulator's real `AndroidKeyStore` (install edge cases: `DeviceKeysInstallEdgeTest`). */
@RunWith(AndroidJUnit4::class)
class DeviceKeysTest {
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

    private fun created(keys: DeviceKeys = DeviceKeys(anyLevel, log)) =
        (keys.newEnrolmentKey() as KeyAttempt.Created).key

    private fun privateKey(alias: String) = keyStore.getKey(alias, null) as PrivateKey

    private fun keyInfo(alias: String): KeyInfo =
        privateKey(
            alias,
        ).let { KeyFactory.getInstance(it.algorithm, "AndroidKeyStore").getKeySpec(it, KeyInfo::class.java) }

    private fun publicKey(spki: ByteArray) = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))

    private fun verifies(
        spki: ByteArray,
        data: ByteArray,
        signature: ByteArray,
    ): Boolean =
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey(spki))
            update(data)
            verify(signature)
        }

    private fun certFor(key: EnrolmentKey): ByteArray =
        HeldCertificate
            .Builder()
            .keyPair(keyStore.getCertificate(key.alias).publicKey, privateKey(key.alias))
            .validityInterval(System.currentTimeMillis(), System.currentTimeMillis() + DAY_MS)
            .signedBy(ca)
            .build()
            .certificate.encoded

    private fun levelOnThisDevice(): KeyLevel = created().also { DeviceKeys(anyLevel, log).abandon(it.alias) }.level

    @After
    fun deleteTestKeys() {
        ourAliases().forEach(keyStore::deleteEntry)
        val spkiLeak = lines.filter { it.length > 40 && it.contains(Regex("[A-Za-z0-9+/]{40,}")) }
        assertEquals("log lines with base64 runs", emptyList<String>(), spkiLeak)
    }

    @Test
    fun sat20KeyIsSignOnlyBothDigestsNoUserAuthAndNotExportable() {
        val key = created()
        val info = keyInfo(key.alias)
        assertEquals(KeyProperties.PURPOSE_SIGN, info.purposes)
        assertEquals(setOf(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256), info.digests.toSet())
        assertFalse(info.isUserAuthenticationRequired)
        assertEquals(256, info.keySize)
        assertNull(privateKey(key.alias).encoded)
    }

    @Test
    fun sat20ShippedPolicyAcceptsHardwareKeysAndRefusesAndDeletesOthers() {
        val level = levelOnThisDevice()
        val attempt = DeviceKeys(KeyLevelPolicy.HARDWARE, log).newEnrolmentKey()
        if (level == KeyLevel.STRONGBOX || level == KeyLevel.TEE) {
            assertTrue("hardware level $level", attempt is KeyAttempt.Created)
        } else {
            assertEquals(KeyAttempt.Refused(level), attempt)
            assertEquals(emptySet<String>(), ourAliases())
        }
    }

    @Test
    fun sat20StrongBoxUnavailableFallsBackAndRecordsTheLevel() {
        val asked = mutableListOf<Boolean>()
        val generator =
            EcKeyGenerator { spec ->
                asked += spec.isStrongBoxBacked
                if (spec.isStrongBoxBacked) throw StrongBoxUnavailableException()
                KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
                    initialize(spec)
                    generateKeyPair()
                }
            }
        val key = created(DeviceKeys(anyLevel, log, generator))
        assertEquals(listOf(true, false), asked)
        assertNotEquals(KeyLevel.STRONGBOX, key.level)
        assertEquals(levelOf(keyInfo(key.alias).securityLevel), key.level)
        assertTrue(lines.any { "strongbox unavailable" in it })
    }

    @Test
    fun sat21EveryAttemptHasAFreshKeyAndAFailedAttemptIsDeleted() {
        val keys = DeviceKeys(anyLevel, log)
        val failed = created(keys)
        keys.abandon(failed.alias)
        val next = created(keys)
        assertNotEquals(failed.alias, next.alias)
        assertFalse(failed.spkiDer().contentEquals(next.spkiDer()))
        assertEquals(setOf(next.alias), ourAliases())
        assertTrue(DeviceKeys(KeyLevelPolicy { false }, log).newEnrolmentKey() is KeyAttempt.Refused)
        assertEquals(setOf(next.alias), ourAliases())
    }

    @Test
    fun sat22SignatureIsDerEcdsaOverExactlyTheInput() {
        val key = created()
        val input = "exactly these bytes".toByteArray()
        val signature = key.sign(input)
        assertTrue(signature.size <= 72 && signature[0] == 0x30.toByte())
        assertTrue(verifies(key.spkiDer(), input, signature))
        assertFalse(verifies(key.spkiDer(), MessageDigest.getInstance("SHA-256").digest(input), signature))
    }

    @Test
    fun sat22EnrolProofDoesNotVerifyAsARenewProofAndViceVersa() {
        val key = created()
        val spki = key.spkiDer()
        val code = "AAAAAAAAAAAAAAAAAAAAAA"
        val enrol = proofBytes(code, spki) ?: error("code shape")
        val renew = ("wayfinch-renew-v1\u0000" + code).toByteArray(Charsets.US_ASCII) + spki
        assertTrue(verifies(spki, enrol, key.sign(enrol)))
        assertFalse(verifies(spki, renew, key.sign(enrol)))
        assertFalse(verifies(spki, enrol, key.sign(renew)))
    }

    @Test
    fun sat23CertificateForAnotherKeyIsRefusedAndNothingChanges() {
        val keys = DeviceKeys(anyLevel, log)
        val key = created(keys)
        val before = keyStore.getCertificate(key.alias).encoded
        val other =
            HeldCertificate
                .Builder()
                .ecdsa256()
                .signedBy(ca)
                .build()
                .certificate.encoded
        assertEquals(InstallResult.KEY_MISMATCH, keys.install(key.alias, other))
        assertEquals(InstallResult.NOT_A_CERTIFICATE, keys.install(key.alias, byteArrayOf(1, 2, 3)))
        assertArrayEquals(before, keyStore.getCertificate(key.alias).encoded)
        assertNull(keys.activeAlias())
    }

    @Test
    fun sat23ReEnrolmentKeepsTheOldIdentityUntilTheNewCertIsInstalled() {
        val keys = DeviceKeys(anyLevel, log)
        val old = created(keys)
        assertEquals(InstallResult.INSTALLED, keys.install(old.alias, certFor(old)))
        val new = created(keys)
        assertEquals(old.alias, keys.activeAlias())
        assertEquals(InstallResult.KEY_MISMATCH, keys.install(new.alias, certFor(old)))
        assertEquals(old.alias, keys.activeAlias())
        assertEquals(InstallResult.INSTALLED, keys.install(new.alias, certFor(new)))
        assertEquals(new.alias, keys.activeAlias())
        assertEquals(setOf(new.alias), ourAliases())
        assertTrue(lines.none { Base64.getEncoder().encodeToString(new.spkiDer()) in it })
    }

    private fun levelOf(securityLevel: Int): KeyLevel =
        when (securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeyLevel.STRONGBOX
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeyLevel.TEE
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeyLevel.SOFTWARE
            else -> KeyLevel.UNKNOWN
        }
}
