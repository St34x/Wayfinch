// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.ProviderException

private const val FOREIGN_ALIAS = "hermeslink-qa-foreign-key"

/** Guards of [DeviceKeys] that the SAT tests do not reach (QA, T1.22): foreign aliases and failing key generation. */
@RunWith(AndroidJUnit4::class)
class DeviceKeysGuardsTest {
    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val anyLevel = KeyLevelPolicy { true }
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun ourAliases() =
        keyStore
            .aliases()
            .toList()
            .filter { it.startsWith("hermeslink-id-") }
            .toSet()

    @After
    fun deleteTestKeys() {
        ourAliases().forEach(keyStore::deleteEntry)
        KeystoreSealer(FOREIGN_ALIAS).destroy()
    }

    @Test
    fun abandonNeverDeletesAKeyThisClassDidNotCreate() {
        KeystoreSealer(FOREIGN_ALIAS).seal(byteArrayOf(1, 2, 3))
        assertTrue(keyStore.containsAlias(FOREIGN_ALIAS))
        DeviceKeys(anyLevel, log).abandon(FOREIGN_ALIAS)
        assertTrue("a foreign alias was deleted", keyStore.containsAlias(FOREIGN_ALIAS))
    }

    @Test
    fun installRefusesAnUnknownAliasOfOurOwnPrefixAndChangesNothing() {
        val keys = DeviceKeys(anyLevel, log)
        val key = (keys.newEnrolmentKey() as KeyAttempt.Created).key
        val cert =
            HeldCertificate
                .Builder()
                .ecdsa256()
                .build()
                .certificate.encoded
        assertEquals(InstallResult.NO_SUCH_KEY, keys.install("hermeslink-id-unknown", cert))
        assertEquals(setOf(key.alias), ourAliases())
    }

    @Test
    fun aProviderErrorFailsTheAttemptWithItsTypeAndLeavesNoKeyAndNoValueInTheLog() {
        val generator = EcKeyGenerator { throw ProviderException("secret-detail-from-keystore") }
        val attempt = DeviceKeys(anyLevel, log, generator).newEnrolmentKey()
        assertEquals(KeyAttempt.Failed("ProviderException"), attempt)
        assertEquals(emptySet<String>(), ourAliases())
        assertTrue(lines.toString(), lines.any { it == "identity key failed error=ProviderException" })
        assertTrue(lines.toString(), lines.none { "secret-detail" in it })
    }

    @Test
    fun aCheckedSecurityErrorFailsTheAttemptWithItsTypeAndLeavesNoKey() {
        val generator = EcKeyGenerator { throw InvalidAlgorithmParameterException("secret-detail") }
        val attempt = DeviceKeys(anyLevel, log, generator).newEnrolmentKey()
        assertEquals(KeyAttempt.Failed("InvalidAlgorithmParameterException"), attempt)
        assertEquals(emptySet<String>(), ourAliases())
    }

    @Test
    fun onlyStrongBoxUnavailableFallsBackToTheTeeSpec() {
        val asked = mutableListOf<Boolean>()
        val generator =
            EcKeyGenerator { spec ->
                asked += spec.isStrongBoxBacked
                throw ProviderException("strongbox refused the spec")
            }
        assertEquals(KeyAttempt.Failed("ProviderException"), DeviceKeys(anyLevel, log, generator).newEnrolmentKey())
        assertEquals(listOf(true), asked)
    }
}
