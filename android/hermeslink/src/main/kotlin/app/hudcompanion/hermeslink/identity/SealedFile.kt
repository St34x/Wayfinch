// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.GeneralSecurityException
import java.security.ProviderException

/**
 * Encrypts one store's bytes under its own key. Every method may throw a `GeneralSecurityException` (for example a
 * `KeyStoreException`) or the `AndroidKeyStore`'s runtime `ProviderException`; [open] throws when it cannot
 * authenticate the bytes. [SealedFile] maps both to its typed results.
 */
public interface Sealer {
    public fun seal(plain: ByteArray): ByteArray

    public fun open(sealed: ByteArray): ByteArray

    /** Deletes the key; a second call is a no-op. */
    public fun destroy()
}

/** What [SealedFile.read] found. */
internal sealed interface FileRead {
    data object Absent : FileRead

    data object Damaged : FileRead

    class Opened(
        val bytes: ByteArray,
    ) : FileRead
}

/**
 * One sealed file of a store: written atomically (a temp file in the same directory, synced, then renamed over the
 * old one). Log lines name the store [kind] and exception types only. No `GeneralSecurityException` or
 * `ProviderException` escapes a method.
 */
internal class SealedFile(
    private val file: File,
    private val sealer: Sealer,
    private val log: IdentityLog,
    private val kind: String,
) {
    private val temp = File(file.path + ".tmp")

    fun write(plain: ByteArray): Boolean {
        val sealed = guarded("write", null) { sealer.seal(plain) }
        return sealed != null && store(sealed)
    }

    fun read(): FileRead = if (file.exists()) readBytes()?.let(::open) ?: FileRead.Damaged else FileRead.Absent

    /**
     * Deletes the file and then the key; both are always tried. True when both are gone; a second call is a no-op
     * that returns true.
     */
    fun wipe(): Boolean {
        temp.delete()
        val fileGone = file.delete() || !file.exists()
        if (!fileGone) log.line("$kind wipe failed error=file")
        val keyGone =
            guarded("wipe", false) {
                sealer.destroy()
                true
            }
        if (fileGone && keyGone) log.line("$kind wipe done")
        return fileGone && keyGone
    }

    private fun store(sealed: ByteArray): Boolean =
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(temp).use {
                it.write(sealed)
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            true
        } catch (e: IOException) {
            failed("write", e)
            false
        }

    private fun readBytes(): ByteArray? =
        try {
            file.readBytes()
        } catch (e: IOException) {
            failed("read", e)
            null
        }

    private fun open(sealed: ByteArray): FileRead =
        guarded<FileRead>("read", FileRead.Damaged) { FileRead.Opened(sealer.open(sealed)) }

    /**
     * Runs one sealer call; a Keystore error (checked, or the runtime `ProviderException`) is logged and becomes
     * [fallback]. One catch per function: detekt cannot resolve the JDK 26 types and calls a second catch unreachable.
     */
    private inline fun <T> guarded(
        step: String,
        fallback: T,
        call: () -> T,
    ): T =
        try {
            providerGuarded(step, fallback, call)
        } catch (e: GeneralSecurityException) {
            failed(step, e)
            fallback
        }

    private inline fun <T> providerGuarded(
        step: String,
        fallback: T,
        call: () -> T,
    ): T =
        try {
            call()
        } catch (e: ProviderException) {
            failed(step, e)
            fallback
        }

    private fun failed(
        step: String,
        e: Exception,
    ) {
        temp.delete()
        log.line("$kind $step failed error=${typeName(e)}")
    }
}
