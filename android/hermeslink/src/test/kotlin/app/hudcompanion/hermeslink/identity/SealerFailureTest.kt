// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import java.security.ProviderException

/** Keystore errors thrown by the sealer end in the stores' typed results, never in an exception to the caller. */
class SealerFailureTest {
    @TempDir
    lateinit var dir: File

    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val tokenFile get() = File(dir, "token.bin")
    private val trustFile get() = File(dir, "trust.bin")
    private val pins = listOf("sha256/" + "A".repeat(43) + "=")

    /** What the `AndroidKeyStore` throws: a runtime `ProviderException` and a checked `KeyStoreException`. */
    private val errors = listOf({ ProviderException("keystore") }, { KeyStoreException("keystore") })

    private class ThrowingSealer(
        private val error: () -> Exception,
    ) : Sealer {
        override fun seal(plain: ByteArray): ByteArray = throw error()

        override fun open(sealed: ByteArray): ByteArray = throw error()

        override fun destroy(): Unit = throw error()
    }

    private fun tokens(sealer: Sealer) = TokenStore(SealedFile(tokenFile, sealer, log, "token"))

    private fun trust(sealer: Sealer) = ServerTrustStore(SealedFile(trustFile, sealer, log, "trust"), log)

    @Test
    fun `save returns false when the Keystore throws`() {
        for (error in errors) {
            assertFalse(tokens(ThrowingSealer(error)).save(Token("planted")))
            assertFalse(trust(ThrowingSealer(error)).save(TrustLoad.Trusted("https://example.com", pins)))
            assertFalse(tokenFile.exists() || trustFile.exists())
        }
        assertTrue(lines.any { it == "token write failed error=ProviderException" }, lines.toString())
    }

    @Test
    fun `load is Unreadable when the Keystore throws`() {
        tokenFile.writeBytes(ByteArray(40))
        trustFile.writeBytes(ByteArray(40))
        for (error in errors) {
            assertEquals(TokenLoad.Unreadable, tokens(ThrowingSealer(error)).load())
            assertEquals(TrustLoad.Unreadable, trust(ThrowingSealer(error)).load())
        }
        assertTrue(lines.any { it == "trust read failed error=KeyStoreException" }, lines.toString())
    }

    @Test
    fun `wipe deletes the file and reports a key that could not be deleted`() {
        for (error in errors) {
            tokenFile.writeBytes(ByteArray(40))
            assertEquals(false, tokens(ThrowingSealer(error)).wipe())
            assertFalse(tokenFile.exists())
        }
        assertTrue(lines.any { it == "token wipe failed error=ProviderException" }, lines.toString())
        assertTrue(lines.none { "wipe done" in it }, lines.toString())
    }

    @Test
    fun `wipe reports a file that could not be deleted and is true once both are gone`() {
        val sealer = SoftwareSealer()
        assertTrue(tokens(sealer).save(Token("planted")))
        dir.setWritable(false)
        try {
            assumeFalse(canCreateIn(dir)) {
                "skipped: the directory is still writable after setWritable(false) (uid 0, or a file system that " +
                    "ignores the bit), so a failed file delete cannot be provoked here"
            }
            assertEquals(false, tokens(sealer).wipe())
        } finally {
            dir.setWritable(true)
        }
        assertEquals(true, tokens(sealer).wipe())
        assertEquals(true, tokens(sealer).wipe())
        assertFalse(tokenFile.exists())
    }

    /** The probe of the read-only case: true when a file can still be created in [directory]. */
    private fun canCreateIn(directory: File): Boolean =
        try {
            File(directory, "probe").createNewFile()
        } catch (expected: IOException) {
            false
        }
}
