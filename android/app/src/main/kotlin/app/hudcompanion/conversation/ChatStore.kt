// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.identity.Sealer
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** The Keystore alias of the chat store's own key (not the identity's, not the to-do list's). */
internal const val CHAT_KEY_ALIAS: String = "chat-v1"

/** What [ChatStore.load] found. */
internal sealed interface ChatRead {
    data class Loaded(
        val book: ChatBook,
    ) : ChatRead

    /** No file yet, or a revocation's wipe was pending (it is finished now). */
    data object Empty : ChatRead

    /** The file could not be read (bad tag, truncated, Keystore error): it was set aside, never overwritten. */
    data object SetAside : ChatRead
}

/**
 * The chat on disk: one sealed file `chat/log.bin` under [dir], the app's private credential-encrypted files directory
 * (`Context.filesDir`, every backup and device-transfer domain excluded by the app's rules). A cache dir (deleted by
 * the system), a device-protected (direct boot) or an external dir, or any dir under [refusedRoots] is refused at
 * construction. No plain byte of the chat reaches the disk; no size or count limit applies to a read or a write.
 *
 * [save] writes atomically (a temp file in the same dir, synced, then renamed over the old one), so a kill in between
 * leaves the previous file. A file [load] cannot read is moved aside to `chat/unreadable-<n>.bin` and kept until a
 * revocation or "Clear chat"; when it cannot be moved, [save] refuses for the life of this object, so it is never
 * written over. [wipe] (the revocation's) writes the wipe-pending flag first, then destroys the key and deletes every
 * file, and clears the flag only when all are gone; after it nothing is saved and no key is made until [reopen] (a
 * new enrolment). This class logs nothing: no log line can carry chat text.
 */
internal class ChatStore(
    dir: File,
    private val sealer: Sealer,
    refusedRoots: List<File> = emptyList(),
) {
    private val home = File(dir, "chat")
    private val file = File(home, "log.bin")
    private val temp = File(home, "log.bin.tmp")
    private val pending = File(home, "wipe-pending")
    private var closed = false
    private var blocked = false

    init {
        require(allowed(dir, refusedRoots)) { "chat store: not app-private credential-encrypted storage" }
    }

    /** The stored chat; a pending wipe is finished first; a damaged file is set aside ([ChatRead.SetAside]). */
    @Synchronized
    fun load(): ChatRead =
        when {
            pending.exists() -> {
                wipe()
                ChatRead.Empty
            }

            !file.exists() -> {
                ChatRead.Empty
            }

            else -> {
                read()
            }
        }

    private fun read(): ChatRead {
        val book = runCatching { ChatCodec.decode(sealer.open(file.readBytes())) }.getOrNull()
        if (book != null) return ChatRead.Loaded(book)
        val aside = generateSequence(1) { it + 1 }.map { File(home, "unreadable-$it.bin") }.first { !it.exists() }
        blocked = !file.renameTo(aside)
        return ChatRead.SetAside
    }

    /** Seals and writes [book] atomically; false when not written (closed, blocked, a wipe pending, a failure). */
    @Synchronized
    fun save(book: ChatBook): Boolean {
        if (closed || blocked || pending.exists()) return false
        val written =
            runCatching {
                val sealed = sealer.seal(ChatCodec.encode(book))
                home.mkdirs()
                FileOutputStream(temp).use {
                    it.write(sealed)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            }
        if (written.isFailure) temp.delete()
        return written.isSuccess
    }

    /** The revocation's crypto-erase: flag first, then key and every file; true when nothing is left. Idempotent. */
    @Synchronized
    fun wipe(): Boolean {
        closed = true
        home.mkdirs()
        if (!pending.exists()) runCatching { pending.createNewFile() }
        val keyGone = runCatching { sealer.destroy() }.isSuccess
        val filesGone = (listOf(file, temp) + setAside()).all { it.delete() || !it.exists() }
        return keyGone && filesGone && (pending.delete() || !pending.exists())
    }

    /** A new enrolment after a revocation: saving (and so a new key) is allowed again. */
    @Synchronized
    fun reopen() {
        closed = false
    }

    /** "Clear chat" of everything: the set-aside unreadable copies go too. */
    @Synchronized
    fun dropSetAside() {
        setAside().forEach { it.delete() }
    }

    private fun setAside(): List<File> = home.listFiles { f -> f.name.startsWith("unreadable-") }?.toList().orEmpty()

    private companion object {
        /** Device-protected storage and shared external storage. */
        val refused = listOf("/data/user_de/", "/storage/", "/sdcard/", "/mnt/")

        /** The names of the app's cache dirs (`Context.cacheDir`, `codeCacheDir`): the system deletes them. */
        val cacheNames = setOf("cache", "code_cache")

        fun allowed(
            dir: File,
            roots: List<File>,
        ): Boolean {
            val path = dir.absoluteFile.normalize().path + "/"
            val underRoot = roots.any { path.startsWith(it.absoluteFile.normalize().path + "/") }
            return refused.none { path.startsWith(it) } && dir.name !in cacheNames && !underRoot
        }
    }
}
