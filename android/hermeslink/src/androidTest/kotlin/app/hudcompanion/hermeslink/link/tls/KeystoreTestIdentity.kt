// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import app.hudcompanion.hermeslink.identity.DeviceKeys
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.InstallResult
import app.hudcompanion.hermeslink.identity.KeyAttempt
import app.hudcompanion.hermeslink.identity.KeyLevelPolicy
import okhttp3.tls.HeldCertificate
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * A device identity made by the real [DeviceKeys] in the emulator's `AndroidKeyStore` (T1.24h item 10): a fresh
 * enrolment key, a leaf for its public key signed by the test [HeldCertificate] device CA, installed with
 * `DeviceKeys.install`, then read back as `activeAlias()` with its stored chain and its non-exportable private key.
 * What T1.23e will hand the link; built here by the test because `DeviceKeys` is not wired into the link yet. [keys]
 * is the instance that installed it (its log goes to the `log` given to [install]).
 */
class KeystoreTestIdentity private constructor(
    val alias: String,
    val keyManager: DeviceKeyManager,
    val keys: DeviceKeys,
) {
    val leaf: X509Certificate get() = keyManager.leaf

    val identity: LinkIdentity get() = LinkIdentity(keyManager)

    companion object {
        private const val PREFIX = "hermeslink-id-"
        private const val HOUR_MS = 60L * 60 * 1000
        private const val DAY_MS = 24 * HOUR_MS

        private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        fun install(
            deviceCa: HeldCertificate,
            log: IdentityLog = IdentityLog { },
        ): KeystoreTestIdentity {
            val keys = DeviceKeys(KeyLevelPolicy { true }, log)
            val key = (keys.newEnrolmentKey() as KeyAttempt.Created).key
            val store = keyStore()
            val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key.spkiDer()))
            val now = System.currentTimeMillis()
            val cert =
                HeldCertificate
                    .Builder()
                    .keyPair(public, store.getKey(key.alias, null) as PrivateKey)
                    .commonName("device")
                    .validityInterval(now - HOUR_MS, now + DAY_MS)
                    .signedBy(deviceCa)
                    .build()
                    .certificate
            check(keys.install(key.alias, cert.encoded) == InstallResult.INSTALLED) { "identity not installed" }
            val active = checkNotNull(keys.activeAlias()) { "no active identity" }
            val chain = store.getCertificateChain(active).map { it as X509Certificate }
            val manager = DeviceKeyManager(active, chain, store.getKey(active, null) as PrivateKey)
            return KeystoreTestIdentity(active, manager, keys)
        }

        /** Every identity alias with its stored chain (base64 DER): equal before and after means no write. */
        fun entries(): Map<String, List<String>> {
            val store = keyStore()
            return store
                .aliases()
                .toList()
                .filter { it.startsWith(PREFIX) }
                .associateWith { alias ->
                    store.getCertificateChain(alias).orEmpty().map { Base64.getEncoder().encodeToString(it.encoded) }
                }
        }

        /** Deletes every identity alias the tests made. */
        fun deleteAll() {
            val store = keyStore()
            store
                .aliases()
                .toList()
                .filter { it.startsWith(PREFIX) }
                .forEach(store::deleteEntry)
        }
    }
}
