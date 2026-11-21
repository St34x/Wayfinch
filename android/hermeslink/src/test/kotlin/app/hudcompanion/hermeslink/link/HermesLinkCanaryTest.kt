// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.PrefsRevokedFlagStorage
import app.hudcompanion.hermeslink.link.revoke.WipePending
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.KeyStoreException
import java.security.MessageDigest

/**
 * T1.24h: the canary (item 1, SEC SF-3), the re-enrolment clear (REV R2-SF1) and the identity of a start
 * re-run (SEC N-8, REV R2-N2), through the facade over the AOSP-mode `FakePrefs`.
 */
class HermesLinkCanaryTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `a stored token over emptied preferences is FLAG_UNREADABLE - zero DNS, nothing wiped`() {
        rig.prefs.aosp = true
        rig.prefs.empty()
        rig.link.start()
        assertEquals(LinkFault.FLAG_UNREADABLE, rig.link.state.value.fault)
        assertEquals(0, rig.tls.dnsCalls.get())
        assertEquals(0, rig.tls.socketCalls.get())
        assertEquals(0, rig.tls.server.requestCount)
        assertTrue(rig.tokens.load() is TokenLoad.Present, "token kept")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "trust kept")
        assertFalse(rig.wiring.flag.isSet())
        assertFalse(WipePending(rig.prefs.prefs).isSet())
    }

    @Test
    fun `an unreadable token counts as stored - FLAG_UNREADABLE without the canary`() {
        File(dir, "token.bin").writeBytes(ByteArray(DAMAGED))
        rig.prefs.empty()
        rig.link.start()
        assertEquals(LinkFault.FLAG_UNREADABLE, rig.link.state.value.fault)
        assertEquals(0, rig.tls.dnsCalls.get())
    }

    @Test
    fun `no canary and no token is normal - no fault`() {
        assertTrue(rig.tokens.wipe())
        rig.prefs.empty()
        rig.link.start()
        assertNull(rig.link.state.value.fault)
        assertEquals(0, rig.tls.dnsCalls.get(), "no token: refused before DNS")
    }

    @Test
    fun `armCanary throws over a false commit`() {
        rig.prefs.commitResult = false
        assertThrows(IllegalStateException::class.java) { rig.wiring.armCanary() }
    }

    @Test
    fun `token and canary - one connect`() {
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        rig.waitForHellos(1)
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `R2-SF1 a re-enrolment clears the pending flag first, so the new token survives the next start`() {
        PrefsRevokedFlagStorage(rig.prefs.prefs).save("a".repeat(SPKI_HEX))
        WipePending(rig.prefs.prefs).mark() // a wipe that kept failing
        assertTrue(rig.wiring.clearAfterNewEnrolment("c".repeat(SPKI_HEX)))
        assertFalse(WipePending(rig.prefs.prefs).isSet())
        assertFalse(rig.wiring.flag.isSet())
        rig.script { it.send(Frames.welcome(0)) }
        rig.link.start()
        rig.waitForHellos(1)
        assertTrue(rig.tokens.load() is TokenLoad.Present, "the new token is kept")
    }

    @Test
    fun `R2-SF1 a clear that cannot be committed returns false`() {
        WipePending(rig.prefs.prefs).mark()
        rig.prefs.commitResult = false
        assertFalse(rig.wiring.clearAfterNewEnrolment("c".repeat(SPKI_HEX)))
        rig.prefs.commitResult = true
        rig.prefs.readFails = true
        assertFalse(rig.wiring.clearAfterNewEnrolment("c".repeat(SPKI_HEX)))
    }

    @Test
    fun `N-8 a start re-run from the pending flag stores the stored identity, not unknown`() {
        WipePending(rig.prefs.prefs).mark()
        rig.link.start()
        assertEquals(LinkState.REVOKED, rig.link.state.value.state)
        val leaf = checkNotNull(rig.identity).leaf
        val spki = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
        val stored = checkNotNull(rig.prefs.raw("revoked_identity"))
        assertEquals(spki.joinToString("") { "%02x".format(it) }, stored)
        assertFalse(rig.wiring.clearAfterNewEnrolment(stored), "the revoked identity is refused")
        assertEquals(LinkState.REVOKED, rig.link.state.value.state)
    }

    @Test
    fun `R12 a revocation whose wipe failed, then a new process over emptied preferences - FLAG_UNREADABLE`() {
        val token = SoftwareSealer()
        val trust = SoftwareSealer()
        val first = LinkRig(dir, keys = RigSetup(StuckKey(token), trust))
        try {
            assertTrue(dir.setWritable(false), "the token file cannot be deleted: the token is left")
            first.wiring.sequence.onSignal(true)
        } finally {
            dir.setWritable(true)
            first.close()
        }
        assertTrue(first.wiring.flag.isSet(), "flag on disk")
        assertTrue(WipePending(first.prefs.prefs).isSet(), "wipe pending")
        val tokenBytes = File(dir, "token.bin").readBytes()
        val trustBytes = File(dir, "trust.bin").readBytes()
        val second = LinkRig(dir, keys = RigSetup(token, trust, enrol = false)) // new prefs: emptied
        try {
            assertTrue(second.tokens.load() is TokenLoad.Present, "token left")
            second.script { it.send(Frames.welcome(0)) }
            second.link.start()
            assertEquals(LinkFault.FLAG_UNREADABLE, second.link.state.value.fault)
            assertEquals(0, second.tls.dnsCalls.get())
            assertEquals(0, second.tls.socketCalls.get())
            assertEquals(0, second.tls.server.requestCount)
            assertFalse(second.link.tryAgain(), "no try again in FLAG_UNREADABLE")
            second.stopWithin()
            second.link.start()
            assertEquals(LinkFault.FLAG_UNREADABLE, second.link.state.value.fault, "stop and start read again")
            assertEquals(0, second.tls.dnsCalls.get())
            assertEquals(0, second.tls.server.requestCount)
            assertArrayEquals(tokenBytes, File(dir, "token.bin").readBytes(), "token as before")
            assertArrayEquals(trustBytes, File(dir, "trust.bin").readBytes(), "trust record as before")
            assertTrue(second.trust.load() is TrustLoad.Trusted, "trust kept")
        } finally {
            second.close()
        }
    }

    /** A sealer whose key cannot be destroyed, so the wipe step fails and stays pending. */
    private class StuckKey(
        private val inner: Sealer,
    ) : Sealer by inner {
        override fun destroy(): Unit = throw KeyStoreException("stuck")
    }

    private companion object {
        const val SPKI_HEX = 64
        const val DAMAGED = 40
    }
}
