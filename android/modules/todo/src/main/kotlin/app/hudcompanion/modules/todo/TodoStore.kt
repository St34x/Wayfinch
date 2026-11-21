// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Encrypts the store's bytes under its own non-exportable key: the host passes the `AndroidKeyStore` AES-256-GCM sealer
 * of the link module (`KeystoreSealer`, alias [KEY_ALIAS]), the same shape. [open] throws when it cannot authenticate.
 */
public interface Sealer {
    public fun seal(plain: ByteArray): ByteArray

    public fun open(sealed: ByteArray): ByteArray

    /** Deletes the key (crypto-erase); a second call is a no-op. */
    public fun destroy()
}

/** Log port. Lines carry counts, states and exception type names, never a title. */
public fun interface TodoLog {
    public fun line(text: String)
}

/** The Keystore alias of the store's key. */
public const val KEY_ALIAS: String = "todo-v1"

/** The biggest store file read; a bigger one counts as damaged and is not read (SAT-DT-264-05). */
public const val MAX_STORE_BYTES: Long = 64L * 1024

/**
 * The list on disk: one sealed file `todo/items.bin` under [dir], the app's private credential-encrypted files
 * directory (`Context.filesDir`, excluded from every backup by the app's rules, T1.17b). A device-protected (direct
 * boot) or external directory is refused at construction (SAT-DT-264-02). No plain byte of the list reaches the disk.
 *
 * [wipe] writes the wipe-pending flag `todo/wipe-pending` FIRST, then destroys the key, deletes the files and clears
 * the flag only when both are gone. While the flag exists [load] returns the empty list and [save] refuses, so a crash
 * mid-wipe leaves no readable item and the re-run (revoked flag set at start) finishes it (SAT-DT-264-03).
 */
public class TodoStore(
    dir: File,
    private val sealer: Sealer,
    private val log: TodoLog,
) {
    private val home = File(dir, "todo")
    private val file = File(home, "items.bin")
    private val temp = File(home, "items.bin.tmp")
    private val pending = File(home, "wipe-pending")

    init {
        require(credentialEncrypted(dir)) { "todo store: not app-private credential-encrypted storage" }
    }

    /** The stored list; empty when absent, wipe-pending, oversized, damaged or not openable (one log line). */
    public fun load(): TodoList =
        when {
            pending.exists() || !file.exists() -> {
                TodoList.EMPTY
            }

            file.length() > MAX_STORE_BYTES -> {
                damaged("size")
            }

            else -> {
                runCatching { TodoCodec.decode(sealer.open(file.readBytes())) }
                    .getOrElse { damaged(it.javaClass.simpleName) }
            }
        }

    /** Seals and writes [list] atomically (temp file, sync, rename). False when not written or a wipe is pending. */
    public fun save(list: TodoList): Boolean {
        if (pending.exists()) return false.also { log.line("todo save refused wipe=pending") }
        val written =
            runCatching {
                val sealed = sealer.seal(TodoCodec.encode(list))
                home.mkdirs()
                FileOutputStream(temp).use {
                    it.write(sealed)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
        written.exceptionOrNull()?.let { log.line("todo save failed error=${it.javaClass.simpleName}") }
        if (written.isFailure) temp.delete()
        return written.isSuccess
    }

    /** Flag first, then key and files; true when nothing is left. Idempotent: a re-run repeats every step. */
    public fun wipe(): Boolean {
        home.mkdirs()
        if (!pending.exists() && !pending.createNewFile()) log.line("todo wipe flag failed")
        val keyGone = runCatching { sealer.destroy() }.isSuccess
        val filesGone = listOf(file, temp).all { it.delete() || !it.exists() }
        val done = keyGone && filesGone && (pending.delete() || !pending.exists())
        log.line("todo wipe done=$done key=$keyGone files=$filesGone")
        return done
    }

    private fun damaged(reason: String): TodoList =
        TodoList.EMPTY.also { log.line("todo store unreadable error=$reason") }

    private companion object {
        /** Device-protected storage (`/data/user_de/`) and shared external storage are refused. */
        val refused = listOf("/data/user_de/", "/storage/", "/sdcard/", "/mnt/")

        fun credentialEncrypted(dir: File): Boolean {
            val path = dir.absoluteFile.normalize().path + "/"
            return refused.none { path.startsWith(it) }
        }
    }
}
