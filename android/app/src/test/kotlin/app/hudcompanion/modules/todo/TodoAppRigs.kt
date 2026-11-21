// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.LocalDateTime
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The `:app` copies of the `:modules:todo` test rigs the revocation tests need (they moved here with
// `registerTodoWipe`, REV R5): a module's test sources are not on another module's test classpath.

/** AES-256-GCM under a key in memory (it survives a store reopen as the Keystore key does). */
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

    fun store(): TodoStore = TodoStore(dir, sealer, TodoLog { lines += it })

    fun book(): TodoBook = TodoBook(store())

    /** Every byte of every file under [dir], by relative path. */
    fun files(): Map<String, ByteArray> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readBytes() }
}

/** A sealer that runs [atDestroy] at the moment the key is destroyed. */
class SpySealer(
    val inner: SoftSealer = SoftSealer(),
) : Sealer by inner {
    var atDestroy: () -> Unit = {}

    override fun destroy() {
        atDestroy()
        inner.destroy()
    }
}

fun pendingFlag(dir: File): File = File(dir, "todo/wipe-pending")

/** A store over [dir] with its own lines; the sealer is the caller's. */
class SpyRig(
    val dir: File,
    val sealer: SpySealer = SpySealer(),
) {
    fun book(): TodoBook = TodoBook(TodoStore(dir, sealer, TodoLog {}))

    /** Every file under [dir] by relative path. */
    fun paths(): Set<String> =
        dir
            .walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(dir).path }
            .toSet()
}

val TodoBook.titles: List<String> get() = list.items.map { it.title }

/** A title the source never holds: built at run time (SAT-DT-264-01). */
fun canary(): String = "canary-" + List(3) { SecureRandom().nextInt(1_000_000) }.joinToString("-")

fun TodoBook.add(
    title: String,
    due: LocalDateTime? = null,
): TodoList = (edit { it.add(title, due) } as Edit.Done).list
