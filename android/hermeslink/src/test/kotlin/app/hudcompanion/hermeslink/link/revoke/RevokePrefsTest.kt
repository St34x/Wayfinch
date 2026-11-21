// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import app.hudcompanion.core.revoke.PersistedRevokedFlag
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.KeyStoreException

/** The storage rule of 2026-10-23 and the "Wipe pending" line of T1.24f (Security N-14). */
class RevokePrefsTest {
    @TempDir
    lateinit var dir: File

    private val fake = FakePrefs()
    private val soft = SoftwareSealer()

    /** A sealer whose key cannot be destroyed, so `TokenStore.wipe()` returns false. */
    private class StuckKey(
        private val inner: Sealer,
    ) : Sealer by inner {
        override fun destroy(): Unit = throw KeyStoreException("stuck")
    }

    private fun tokens(sealer: Sealer) =
        TokenStore(SealedFile(File(dir, "token.bin"), sealer, IdentityLog { }, "token"))

    private fun run(store: TokenStore) = RevokeWiring(fake.prefs, store, RevocationLog { }).sequence.run()

    @Test
    fun `save over a false commit throws, and the flag read throws until a commit succeeds`() {
        fake.commitResult = false
        val flag = PersistedRevokedFlag(PrefsRevokedFlagStorage(fake.prefs))
        assertThrows<IllegalStateException> { PrefsRevokedFlagStorage(fake.prefs).save("a".repeat(64)) }
        assertThrows<IllegalStateException> { flag.set("a".repeat(64)) }
        assertThrows<IllegalStateException>("not persisted: a read throws until a commit succeeds") { flag.isSet() }
        assertEquals(0, fake.applies.get())
        fake.commitResult = true
        flag.set("a".repeat(64))
        assertTrue(PersistedRevokedFlag(PrefsRevokedFlagStorage(fake.prefs)).isSet())
    }

    @Test
    fun `a wipe that returns false keeps the pending flag, also in a new instance, and a working wipe clears it`() {
        assertTrue(tokens(soft).save(Token("planted-token")))
        val stuck = tokens(StuckKey(soft))
        val first = run(stuck)
        assertEquals(1, first.failures.size, first.toString())
        assertTrue(WipePending(fake.prefs).isSet(), "pending after a wipe that returned false")
        val second = run(tokens(soft))
        assertEquals(emptyList<Any>(), second.failures)
        assertFalse(WipePending(fake.prefs).isSet(), "pending after a wipe that returned true")
        assertEquals(TokenLoad.Missing, tokens(soft).load())
    }

    @Test
    fun `SF-2 a value only in memory after a false commit never reads as stored`() {
        fake.aosp = true
        fake.commitResult = false
        val flag = PersistedRevokedFlag(PrefsRevokedFlagStorage(fake.prefs))
        assertThrows<IllegalStateException> { flag.set("a".repeat(64)) }
        assertEquals("a".repeat(64), fake.raw("revoked_identity"), "the fake keeps it in memory, as Android does")
        assertThrows<IllegalStateException> { flag.isSet() }
        fake.commitResult = true
        assertTrue(flag.isSet(), "the next read commits it again")
        fake.commitResult = false
        assertTrue(flag.isSet(), "synced: no commit on read")
    }

    @Test
    fun `SF-3 the canary is the first read of the start check - no flag re-commit before it`() {
        assertTrue(tokens(soft).save(Token("planted-token")))
        val wiring = RevokeWiring(fake.prefs, tokens(soft), RevocationLog { })
        wiring.armCanary()
        fake.aosp = true
        fake.commitResult = false
        assertThrows<IllegalStateException> { wiring.flag.set("a".repeat(64)) } // the flag's pref is unsynced now
        fake.empty()
        fake.commitResult = true
        fake.log.clear()
        assertThrows<IllegalStateException> { wiring.resumeAtStart() }
        assertEquals("read link_canary", fake.log.first(), fake.log.toString())
    }

    @Test
    fun `SF-1 a pending wipe at start re-runs the sequence although the revoked flag is unset`() {
        assertTrue(tokens(soft).save(Token("planted-token")))
        val wiring = RevokeWiring(fake.prefs, tokens(soft), RevocationLog { })
        WipePending(fake.prefs).mark()
        assertFalse(wiring.flag.isSet())
        val result = wiring.resumeAtStart()
        assertEquals(emptyList<Any>(), result?.failures)
        assertTrue(wiring.flag.isSet(), "step 0 wrote the lost flag again")
        assertFalse(WipePending(fake.prefs).isSet())
        assertEquals(TokenLoad.Missing, tokens(soft).load())
        assertEquals(null, RevokeWiring(FakePrefs().prefs, tokens(soft), RevocationLog { }).resumeAtStart())
    }
}
