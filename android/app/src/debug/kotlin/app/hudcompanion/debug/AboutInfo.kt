// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

private const val LOW_BYTE = 0xff

private val VERSION_NAME = Regex("""[0-9]+\.[0-9]+\.[0-9]+-([0-9a-f]{8,40})""")

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and LOW_BYTE) }

/** SHA-256 of the bytes as 64 lower-case hex digits. */
internal fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

/** SHA-256 of a file's bytes, read in a stream (an APK is tens of MB). */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { it.copyTo(DigestOutputStream(OutputStream.nullOutputStream(), digest)) }
    return hex(digest.digest())
}

/** The commit part of a version name `0.0.<n>-<hash>` (T1.246a), or `?` for any other name. */
internal fun commitOf(versionName: String): String = VERSION_NAME.matchEntire(versionName)?.groupValues?.get(1) ?: "?"

internal enum class PinStatus { SAME, DIFFERENT, UNSET }

/** The installed signing certificates against the pinned one: exactly one signer, equal to the pin, is SAME. */
internal fun pinStatus(
    installed: List<String>,
    pin: String,
): PinStatus =
    when {
        pin.isEmpty() -> PinStatus.UNSET
        installed.size == 1 && installed.single() == pin -> PinStatus.SAME
        else -> PinStatus.DIFFERENT
    }

/** What the About screen shows about the installed build. */
internal data class AboutFacts(
    val versionName: String,
    val versionCode: Long,
    val apkSha256: String,
    val signers: List<String>,
    val pin: String,
)
