// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.ServerTrustStore
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.FakePrefs
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** T1.376a: the staged records and the swap record over a software sealer and in-memory preferences. */
class SwapStoresTest {
    @TempDir
    lateinit var dir: File

    private val log = IdentityLog { }

    private fun tokens(name: String) = TokenStore(SealedFile(File(dir, "$name.bin"), SoftwareSealer(), log, name))

    private fun trust(name: String) =
        ServerTrustStore(SealedFile(File(dir, "$name.bin"), SoftwareSealer(), log, name), log)

    @Test
    fun `staged records round-trip in their own files and their wipe leaves the current token alone`() {
        val current = tokens("token")
        assertTrue(current.save(Token(SwapWorld.OLD_TOKEN)))
        val staged = StagedStores(tokens("token-staged"), trust("trust-staged"))
        assertEquals(Staged.Absent, staged.load())
        assertTrue(staged.save(Token(SwapWorld.NEW_TOKEN), SwapWorld.trusted(SwapWorld.NEW_ORIGIN)))
        val loaded = staged.load() as Staged.Present
        assertEquals(SwapWorld.NEW_TOKEN, loaded.token.value)
        assertEquals(SwapWorld.NEW_ORIGIN, loaded.trust.origin)
        assertTrue(staged.wipe())
        assertEquals(Staged.Absent, staged.load())
        assertEquals(SwapWorld.OLD_TOKEN, (current.load() as TokenLoad.Present).token.value)
    }

    @Test
    fun `a lone staged token or a lone staged trust record is damaged, never present`() {
        val nothing = StagedStores(tokens("t1"), trust("r1"))
        val tokenOnly = tokens("t2")
        assertTrue(tokenOnly.save(Token(SwapWorld.NEW_TOKEN)))
        assertEquals(Staged.Damaged, StagedStores(tokenOnly, trust("r2")).load())
        val trustOnly = trust("r3")
        assertTrue(trustOnly.save(SwapWorld.trusted(SwapWorld.NEW_ORIGIN)))
        assertEquals(Staged.Damaged, StagedStores(tokens("t3"), trustOnly).load())
        assertEquals(Staged.Absent, nothing.load())
    }

    @Test
    fun `the swap record round-trips alias and certificate and clears both`() {
        val prefs = FakePrefs()
        val record = PrefsSwapRecord(prefs.prefs)
        assertNull(record.read())
        assertTrue(record.write(SwapCommit(SwapWorld.NEW_ALIAS, byteArrayOf(9, 8, 7))))
        val read = checkNotNull(record.read())
        assertEquals(SwapWorld.NEW_ALIAS, read.alias)
        assertArrayEquals(byteArrayOf(9, 8, 7), read.certDer)
        assertTrue(record.clear())
        assertNull(record.read())
    }

    @Test
    fun `a half record reads as an error and a failed commit write is false`() {
        val prefs = FakePrefs()
        prefs.prefs
            .edit()
            .putString("swap_alias", SwapWorld.NEW_ALIAS)
            .commit()
        assertThrows<IllegalStateException> { PrefsSwapRecord(prefs.prefs).read() }
        val failing = FakePrefs().apply { commitResult = false }
        assertFalse(PrefsSwapRecord(failing.prefs).write(SwapCommit(SwapWorld.NEW_ALIAS, byteArrayOf(1))))
    }
}
