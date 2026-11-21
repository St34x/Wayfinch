// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import okhttp3.CertificatePinner
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Pin spellings at the stored-record boundary: `sha256/` and exactly 44 base64 characters that decode to 32 bytes.
 * A wrong length (43, 45), a padding variant, a non-base64 character or the URL alphabet makes the record
 * `Unreadable` on load (or is refused by [TrustLoad.Trusted] before it can be saved).
 */
class PinFormatEdgeTest {
    @TempDir
    lateinit var dir: File

    private val log = IdentityLog { }

    private fun store() = ServerTrustStore(SealedFile(File(dir, "trust.bin"), SoftwareSealer(), log, "trust"), log)

    /** What the store reads back for a record holding [pins]; null when [TrustLoad.Trusted] refuses them at once. */
    private fun readBack(vararg pins: String): TrustLoad? {
        val store = store()
        val trusted = runCatching { TrustLoad.Trusted("https://h.example.com", pins.toList()) }.getOrNull()
        if (trusted == null) return null
        assertTrue(store.save(trusted))
        return store.load()
    }

    private fun assertRefused(body: String) {
        val read = readBack("sha256/$body")
        assertTrue(read == null || read == TrustLoad.Unreadable, "sha256/$body -> $read")
    }

    @Test
    fun `pin lengths 43 and 45, other padding and a wrong byte count are refused, 44 characters for 32 bytes load`() {
        val loaded = readBack("sha256/" + "A".repeat(CHARS - 1) + "=")
        assertTrue(loaded is TrustLoad.Trusted, "control: $loaded")
        listOf(
            "A".repeat(CHARS - 1),
            "A".repeat(CHARS - 2) + "=",
            "A".repeat(CHARS + 1),
            "A".repeat(CHARS) + "=",
            "A".repeat(CHARS - 1) + "==",
            "A".repeat(CHARS - 2) + "==",
            "A".repeat(CHARS),
            "A".repeat(CHARS - 3) + "===",
        ).forEach(::assertRefused)
    }

    @Test
    fun `characters outside the standard alphabet are refused at 44 characters`() {
        val head = "A".repeat(CHARS - 2)
        listOf("!=", "*=", "\u00e9=", "-=", "_=", " =", "\t=", "A#", "==").forEach { assertRefused(head + it) }
        assertRefused("A".repeat(CHARS / 2) + " " + "A".repeat(CHARS / 2 - 2) + "=")
        assertRefused("A".repeat(CHARS / 2) + "=" + "A".repeat(CHARS / 2 - 2) + "=")
        assertRefused("A".repeat(CHARS - 1) + "\u0661")
        assertRefused("-".repeat(CHARS - 1) + "=")
        assertRefused("_".repeat(CHARS - 1) + "=")
    }

    @Test
    fun `a prefix other than sha256 slash, or none, or an empty body never reaches the pinner`() {
        val body = "A".repeat(CHARS - 1) + "="
        listOf(body, "SHA256/$body", "sha1/$body", "sha256:$body", " sha256/$body", "sha256/").forEach {
            val read = readBack(it)
            assertTrue(read == null || read == TrustLoad.Unreadable, "$it -> $read")
        }
    }

    @Test
    fun `every pin that loads is one OkHttp accepts`() {
        val pins = listOf("A".repeat(CHARS - 2) + "E=", "/".repeat(CHARS - 2) + "w=", "A".repeat(CHARS - 1) + "=")
        pins.forEach { body ->
            val loaded = readBack("sha256/$body") as TrustLoad.Trusted
            assertDoesNotThrow { CertificatePinner.Builder().add("h.example.com", loaded.pins.single()).build() }
        }
    }

    private companion object {
        const val CHARS = 44
    }
}
