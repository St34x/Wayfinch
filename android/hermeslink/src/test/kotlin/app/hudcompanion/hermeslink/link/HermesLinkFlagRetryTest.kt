// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * SEC SF-11 (the SEC probe Q1c/Q1d): a flag commit that failed (Android keeps it in memory) is committed again by a
 * later `start()` of the same process once the disk recovers, so the next process still starts `REVOKED`.
 */
class HermesLinkFlagRetryTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `SEC SF-11 a recovered disk gets the flag at the next start and the next process is REVOKED`() {
        val token = SoftwareSealer()
        val trust = SoftwareSealer()
        val first = LinkRig(dir, keys = RigSetup(token, trust))
        val prefs = first.prefs
        try {
            prefs.aosp = true
            prefs.commitResult = false
            first.revoke()
            first.link.start()
            first.waitForState(LinkState.REVOKED)
            assertEquals(LinkFault.PERSIST_FAILED, first.link.state.value.fault)
            assertNull(prefs.onDisk(FLAG), "the failed commit left the flag in memory only")
            prefs.commitResult = true // the disk recovers while the process lives
            first.stopWithin()
            first.link.start()
            assertEquals(LinkState.REVOKED, first.link.state.value.state)
            assertNull(first.link.state.value.fault, "the start re-run wrote the flag")
            assertNotNull(prefs.onDisk(FLAG), "the flag is on disk before the process ends")
            assertNull(prefs.onDisk(PENDING), "the wipe-pending mark is cleared")
            assertEquals(TokenLoad.Missing, first.tokens.load())
            assertEquals(1, first.tls.server.requestCount)
            assertEquals(1, first.tls.dnsCalls.get())
        } finally {
            first.close()
        }
        val second = LinkRig(dir, keys = RigSetup(token, trust, enrol = false, prefs = prefs.restarted()))
        try {
            second.link.start()
            assertEquals(LinkState.REVOKED, second.link.state.value.state, "next process: REVOKED, not TOKEN_MISSING")
            assertNull(second.link.state.value.refused)
            assertEquals(0, second.tls.dnsCalls.get())
            assertEquals(0, second.tls.server.requestCount)
        } finally {
            second.close()
        }
    }

    private companion object {
        const val FLAG = "revoked_identity"
        const val PENDING = "wipe_pending"
    }
}
