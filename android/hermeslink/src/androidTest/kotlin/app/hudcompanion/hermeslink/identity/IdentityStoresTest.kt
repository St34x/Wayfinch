// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID

/** SAT-PL-24, 26, 27 on the emulator: the real Keystore sealer and the app's credential-encrypted files dir. */
@RunWith(AndroidJUnit4::class)
class IdentityStoresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val lines = mutableListOf<String>()
    private val log = IdentityLog { lines += it }
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val pins = listOf("sha256/" + "A".repeat(43) + "=", "sha256/" + "B".repeat(42) + "A=")

    private fun stores() = IdentityStores(context, log)

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean =
        (0..size - needle.size).any { start -> needle.indices.all { this[start + it] == needle[it] } }

    @After
    fun wipeEverything() {
        stores().tokens.wipe()
        File(stores().directory, "trust.bin").delete()
        KeystoreSealer("hermeslink-trust-key").destroy()
    }

    @Test
    fun sat24TokenIsSealedSurvivesReopeningAndWipeRemovesItAndItsKey() {
        val token = "planted-token-" + UUID.randomUUID()
        assertTrue(stores().tokens.save(Token(token)))
        val files =
            context.dataDir
                .walkTopDown()
                .filter { it.isFile && it.canRead() }
                .toList()
        assertTrue(files.any { it.name == "token.bin" })
        files.forEach { assertFalse(it.path, it.readBytes().containsBytes(token.toByteArray())) }
        assertEquals(token, (stores().tokens.load() as TokenLoad.Present).token.value)
        assertTrue(keyStore.containsAlias("hermeslink-token-key"))
        stores().tokens.wipe()
        assertFalse(keyStore.containsAlias("hermeslink-token-key"))
        stores().tokens.wipe()
        assertEquals(TokenLoad.Missing, stores().tokens.load())
        assertTrue(lines.none { token in it })
    }

    @Test
    fun sat26PinStoreHoldsExactlyThePayloadPins() {
        assertTrue(stores().serverTrust.save(TrustLoad.Trusted("https://example.com", pins)))
        val loaded = stores().serverTrust.load() as TrustLoad.Trusted
        assertEquals("https://example.com", loaded.origin)
        assertEquals(pins, loaded.pins)
    }

    @Test
    fun sat26DamagedOrEmptyPinStoreIsUnreadableNeverUnpinned() {
        val file = File(stores().directory, "trust.bin")
        stores().serverTrust.save(TrustLoad.Trusted("https://example.com", pins))
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertEquals(TrustLoad.Unreadable, stores().serverTrust.load())
        file.writeBytes(KeystoreSealer("hermeslink-trust-key").seal("https://example.com".toByteArray()))
        assertEquals(TrustLoad.Unreadable, stores().serverTrust.load())
        file.writeBytes(ByteArray(0))
        assertEquals(TrustLoad.Unreadable, stores().serverTrust.load())
    }

    @Test
    fun sat27StoresResolveUnderCredentialEncryptedStorage() {
        assertFalse(context.isDeviceProtectedStorage)
        val stores = stores()
        assertTrue(stores.tokens.save(Token("planted")))
        assertTrue(File(stores.directory, "token.bin").isFile)
        assertTrue(stores.directory.canonicalPath.startsWith(context.filesDir.canonicalPath + "/"))
        val deviceProtected = context.createDeviceProtectedStorageContext()
        assertFalse(stores.directory.canonicalPath.startsWith(deviceProtected.dataDir.canonicalPath + "/"))
        assertThrows(IllegalArgumentException::class.java) { IdentityStores(deviceProtected, log) }
    }
}
