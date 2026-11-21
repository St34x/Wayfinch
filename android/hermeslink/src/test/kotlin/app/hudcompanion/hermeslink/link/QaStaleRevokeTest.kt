// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.DeviceKeyManager
import app.hudcompanion.hermeslink.link.tls.LinkIdentity
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * QA T1.376a, SEC-SPEC-01 from the spec text: "Given a re-enrolment swapped identity A for B, When an attempt built
 * with A gets the marked 403 (and, separately, A's session gets 4403), Then B's alias, token, trust are intact, no
 * revoked flag is set, no route happens and the log shows stale=true." Here the swap happens while A's attempt or
 * session is live (the stores hand out B only after A's hello), and the guard must not stay shut afterwards.
 */
class QaStaleRevokeTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SEC-SPEC-01 QA a 4403 on A's live session after the swap committed B wipes nothing`() {
        val swapped = CountDownLatch(1)
        rig.script { ws ->
            check(swapped.await(WAIT_S, TimeUnit.SECONDS)) { "swap never signalled" }
            ws.close(CLOSE_REVOKED, null)
        }
        rig.link.start()
        rig.waitForHellos(1) // A's session is live
        val before = rig.identity
        rig.identity = otherIdentity() // the swap commits B
        assertNotEquals(before?.leaf, rig.identity?.leaf)
        swapped.countDown()
        awaitLine("stale=true")
        assertIntact()
    }

    @Test
    fun `SEC-SPEC-01 QA the marked 403 on A's attempt after the swap wipes nothing, and B's own revoke still wipes`() {
        val other = otherIdentity()
        rig.beforeInputs = { if (rig.inputReads.get() >= 1) rig.identity = other } // A built, then B committed
        rig.revoke()
        rig.link.start()
        rig.tls.taken()
        awaitLine("stale=true")
        assertIntact()
        // the guard does not stay shut: a fresh attempt built with B that gets the marked 403 is a real revoke
        rig.stopWithin()
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        assertTrue(rig.wiring.flag.isSet(), "B's own revocation sets the flag")
        assertEquals(TokenLoad.Missing, rig.tokens.load())
    }

    private fun assertIntact() {
        assertNotEquals(LinkState.REVOKED, rig.link.state.value.state, "no route")
        assertFalse(rig.wiring.flag.isSet(), "no revoked flag")
        assertTrue(rig.tokens.load() is TokenLoad.Present, "token kept")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "trust kept")
    }

    private fun awaitLine(part: String) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (rig.logLines.none { part in it } && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(rig.logLines.any { part in it }) { "no line with $part" }
    }

    private fun otherIdentity(): LinkIdentity {
        val leaf =
            HeldCertificate
                .Builder()
                .commonName("device-b-qa")
                .signedBy(rig.tls.deviceCa)
                .validityInterval(rig.tls.start.toEpochMilli(), rig.tls.notAfter.toEpochMilli())
                .build()
        return LinkIdentity(DeviceKeyManager("wf-identity-b-qa", listOf(leaf.certificate), leaf.keyPair.private))
    }

    private companion object {
        const val CLOSE_REVOKED = 4403
        const val WAIT_S = 5L
        const val POLL_MS = 20L
    }
}
