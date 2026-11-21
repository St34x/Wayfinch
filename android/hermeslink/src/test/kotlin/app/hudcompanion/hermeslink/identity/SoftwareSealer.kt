// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-GCM over a JCA software key: the JVM stand-in for the Keystore sealer (IV, then ciphertext). */
internal class SoftwareSealer : Sealer {
    var key: SecretKey? = null
    var destroyCalls = 0

    override fun seal(plain: ByteArray): ByteArray {
        val key =
            key ?: KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
                .also { key = it }
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val key = key ?: throw AEADBadTagException("no key")
        if (sealed.size <= 12) throw AEADBadTagException("too short")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    override fun destroy() {
        destroyCalls++
        key = null
    }
}

/** True when [needle] occurs in this array. */
internal fun ByteArray.containsBytes(needle: ByteArray): Boolean =
    (0..size - needle.size).any { start -> needle.indices.all { this[start + it] == needle[it] } }
