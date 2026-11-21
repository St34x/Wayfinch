// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Base64

/** The two stores over a software sealer on the JVM (the Keystore halves run on the emulator). */
class StoresTest {
    @TempDir
    lateinit var dir: File

    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val tokenSealer = SoftwareSealer()
    private val trustSealer = SoftwareSealer()
    private val tokenFile get() = File(dir, "token.bin")
    private val trustFile get() = File(dir, "trust.bin")

    private fun tokens() = TokenStore(SealedFile(tokenFile, tokenSealer, log, "token"))

    private fun trust() = ServerTrustStore(SealedFile(trustFile, trustSealer, log, "trust"), log)

    private val plantedToken = "planted-token-0f3c9a"
    private val spkiBase64 = Base64.getEncoder().encodeToString(ByteArray(91) { it.toByte() })
    private val pins = listOf(pin(0), pin(1))

    /** A canonical SHA-256 pin of 32 bytes [n]. */
    private fun pin(n: Int) = "sha256/" + Base64.getEncoder().encodeToString(ByteArray(32) { n.toByte() })

    @Test
    fun `token round-trips sealed, a damaged file is unreadable, wipe is idempotent`() {
        assertTrue(tokens().save(Token(plantedToken)))
        assertFalse(tokenFile.readBytes().containsBytes(plantedToken.toByteArray()))
        assertFalse(File(tokenFile.path + ".tmp").exists())
        assertEquals(plantedToken, (tokens().load() as TokenLoad.Present).token.value)
        tokenFile.writeBytes(tokenFile.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertEquals(TokenLoad.Unreadable, tokens().load())
        tokens().wipe()
        tokens().wipe()
        assertFalse(tokenFile.exists())
        assertEquals(2, tokenSealer.destroyCalls)
        assertEquals(TokenLoad.Missing, tokens().load())
    }

    @Test
    fun `a token left behind without its key is unreadable`() {
        tokens().save(Token(plantedToken))
        tokenSealer.key = null
        assertEquals(TokenLoad.Unreadable, tokens().load())
        assertEquals("Token(redacted)", Token(plantedToken).toString())
    }

    @Test
    fun `SAT-PL-26 trust store holds exactly the pins and never loads an unpinned record`() {
        assertEquals(TrustLoad.Missing, trust().load())
        assertTrue(trust().save(TrustLoad.Trusted("https://example.com", pins)))
        val loaded = trust().load() as TrustLoad.Trusted
        assertEquals("https://example.com" to pins, loaded.origin to loaded.pins)
        trustFile.writeBytes(trustSealer.seal("https://example.com".toByteArray()))
        assertEquals(TrustLoad.Unreadable, trust().load())
        trustFile.writeBytes(ByteArray(3))
        assertEquals(TrustLoad.Unreadable, trust().load())
        trustFile.writeBytes(trustSealer.seal(("https://example.com\n" + pins[0] + "\n" + pins[0]).toByteArray()))
        assertEquals(TrustLoad.Unreadable, trust().load())
    }

    @Test
    fun `a trusted record needs 1 to 8 distinct well-formed pins`() {
        assertThrows<IllegalArgumentException> { TrustLoad.Trusted("https://example.com", emptyList()) }
        assertThrows<IllegalArgumentException> {
            TrustLoad.Trusted("https://example.com", (1..9).map(::pin))
        }
        assertThrows<IllegalArgumentException> { TrustLoad.Trusted("https://example.com", listOf("sha256/")) }
        assertThrows<IllegalArgumentException> { TrustLoad.Trusted("https://example.com", listOf("A=")) }
        assertEquals(8, TrustLoad.Trusted("https://example.com", (1..8).map(::pin)).pins.size)
    }

    @Test
    fun `SAT-PL-25 no log line or exception message holds the token, a pin, the SPKI or a PEM`() {
        val messages = mutableListOf<String?>()
        tokens().save(Token(plantedToken))
        trust().save(TrustLoad.Trusted("https://example.com", pins))
        tokens().load()
        trust().load()
        tokenFile.writeBytes(tokenFile.readBytes().copyOf(20))
        tokens().load()
        trustFile.writeBytes(trustSealer.seal("$spkiBase64\n-----BEGIN CERTIFICATE-----".toByteArray()))
        trust().load()
        messages +=
            runCatching { TrustLoad.Trusted("https://example.com", listOf(plantedToken)) }.exceptionOrNull()?.message
        tokens().wipe()
        tokens().load()
        assertTrue(lines.any { "token read failed" in it }, lines.toString())
        val secrets = listOf(plantedToken, spkiBase64, "BEGIN") + pins.map { it.removePrefix("sha256/") }
        for (text in lines + messages.filterNotNull()) {
            secrets.forEach { assertFalse(it in text, "secret in: $text") }
        }
    }

    @Test
    fun `the shipped key policy accepts StrongBox and TEE only`() {
        val accepted = KeyLevel.entries.filter(KeyLevelPolicy.HARDWARE::accepts)
        assertEquals(listOf(KeyLevel.STRONGBOX, KeyLevel.TEE), accepted)
    }
}
