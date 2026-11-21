// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The test stand-in of the Keystore sealer: AES-256-GCM under a key held in memory (it survives a store reopen as the
 * Keystore key does). [failDestroy] makes the next destroy throw, as a crash in the middle of a wipe would stop it.
 */
class SoftSealer : Sealer {
    private var key: SecretKey? = null
    var failDestroy = 0
    val destroyed: Boolean get() = key == null
    var onDestroy: () -> Unit = {}

    override fun seal(plain: ByteArray): ByteArray {
        val k =
            key ?: KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
                .also { key = it }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        val k = key ?: throw GeneralSecurityException("no key")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    override fun destroy() {
        onDestroy()
        if (failDestroy > 0) {
            failDestroy--
            throw GeneralSecurityException("killed mid-wipe")
        }
        key = null
    }
}

/** A store, its log and its sealer over one app-private directory of a test. */
class StoreRig(
    val dir: File,
    val sealer: SoftSealer = SoftSealer(),
) {
    val lines = mutableListOf<String>()
    val log = TodoLog { lines += it }

    fun store(): TodoStore = TodoStore(dir, sealer, log)

    fun book(): TodoBook = TodoBook(store())

    /** Every byte of every file under [dir], by relative path. */
    fun files(): Map<String, ByteArray> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes() }
}

/** A title the source never holds: built at run time (SAT-DT-264-01). */
fun canary(): String = "canary-" + List(3) { SecureRandom().nextInt(1_000_000) }.joinToString("-")

fun TodoBook.add(
    title: String,
    due: java.time.LocalDateTime? = null,
): TodoList = (edit { it.add(title, due) } as Edit.Done).list
