// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * The link's client identity, read from the `AndroidKeyStore` at every call (T1.339): [alias] is the active alias of
 * the enrolment's `DeviceKeys` (read again each time, never cached: a null may be temporary), then that alias's
 * certificate chain and private key. A null alias, a missing chain or key, or a read that throws gives null (the
 * planner's `NO_IDENTITY`); nothing is thrown. No other alias is ever used: there is no fallback identity (SEC R1).
 */
internal class KeystoreIdentity(
    private val alias: () -> String?,
    private val keyStore: () -> KeyStore = { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } },
) {
    fun read(): LinkIdentity? = runCatching { readOrNull() }.getOrNull()

    private fun readOrNull(): LinkIdentity? {
        val name = alias() ?: return null
        val store = keyStore()
        val chain = store.getCertificateChain(name)?.map { it as X509Certificate }.orEmpty()
        val key = store.getKey(name, null) as? PrivateKey
        return if (chain.isEmpty() || key == null) null else LinkIdentity(DeviceKeyManager(name, chain, key))
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
