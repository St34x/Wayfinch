// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.PrefsRevokedFlagStorage
import app.hudcompanion.hermeslink.link.revoke.spkiSha256Hex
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

/**
 * SEC-SPEC-01 (T1.376a, B1): a revocation signal on an attempt or session built from identity A, arriving after a
 * re-enrolment swap made B the stored identity, is stale: no flag, no wipe, no route, `stale=true` logged. The
 * control: the same signal while A is still the stored identity wipes as before. The swap is simulated by the stores
 * handing out B from the second read on (the first read built the attempt with A).
 */
class HermesLinkStaleRevokeTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SEC-SPEC-01 a marked 403 for the old identity after the swap wipes nothing and does not route`() {
        swapAfterTheFirstRead()
        rig.revoke()
        rig.link.start()
        rig.tls.taken()
        awaitLine("stale=true")
        assertIntact()
    }

    @Test
    fun `SEC-SPEC-01 a 4403 on the old identity's session after the swap wipes nothing and does not route`() {
        swapAfterTheFirstRead()
        rig.script { it.close(CLOSE_REVOKED, null) }
        rig.link.start()
        rig.waitForHellos(1)
        awaitLine("stale=true")
        assertIntact()
    }

    @Test
    fun `SEC-SPEC-01 control - the marked 403 for the current identity still wipes`() {
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        assertTrue(rig.wiring.flag.isSet())
        assertEquals(TokenLoad.Missing, rig.tokens.load())
        assertFalse(rig.logLines.any { "stale=true" in it })
    }

    /**
     * SEC-SPEC-01 "A's leftovers are gone": after the stale signal the identity a later revocation records is B's,
     * not A's (A's attempt had remembered A). Planted negative: drop the `remember` of the stored leaf -> red.
     */
    @Test
    fun `SEC-SPEC-01 a stale signal leaves no trace of A - a later revocation records B`() {
        val other = swapAfterTheFirstRead()
        rig.script { it.close(CLOSE_REVOKED, null) }
        rig.link.start()
        rig.waitForHellos(1)
        awaitLine("stale=true")
        rig.wiring.sequence.run()
        assertEquals(spkiSha256Hex(other.leaf), PrefsRevokedFlagStorage(rig.prefs.prefs).load())
    }

    /**
     * QA I-1 (T1.376a fix round): a link a committed swap retired (`stop(retire = true)`, the owner's swap hook) treats
     * every later revocation signal as stale, even while the stored identity is still A (the swap writes the new
     * token and trust over A's after the stop). The retire lands while an attempt is in flight (after it read the
     * stores, before its marked 403 comes back), as it does on the phone. Planted negative: ignore `retired` -> the
     * marked 403 wipes -> red.
     */
    @Test
    fun `QA I-1 a retired link's marked 403 wipes nothing while A is still stored`() {
        rig.beforeInputs = { if (rig.inputReads.get() == 0) rig.link.stop(retire = true) }
        rig.revoke()
        rig.link.start()
        rig.tls.taken()
        awaitLine("stale=true")
        assertIntact()
        assertNotEquals(LinkState.REVOKED, rig.link.state.value.state)
    }

    /**
     * REV R-2: a link a swap retired can never be started again (it would run outside its owner, with A's key or as a
     * second link of B): `start()` reads nothing and opens no socket. Control: a plain stop still starts again.
     * Planted negative: drop the `retired` check in `start()` -> it reads the stores and connects -> red.
     */
    @Test
    fun `REV R-2 a retired link does not start again, a plainly stopped one does`() {
        rig.link.stop(retire = true)
        rig.link.start()
        assertEquals(0, rig.inputReads.get(), "a retired link read the stores")
        assertFalse(rig.link.state.value.started, "a retired link is started")
        assertEquals(0, rig.tls.server.requestCount, "a retired link connected")
        val plain = LinkRig(File(dir, "plain").apply { mkdirs() })
        try {
            plain.link.stop()
            plain.link.start()
            assertEquals(1, plain.inputReads.get(), "control: a stopped link starts again")
        } finally {
            plain.close()
        }
    }

    /** The stores give B from the second read on: the attempt was built with A, then the swap committed B. */
    private fun swapAfterTheFirstRead(): LinkIdentity {
        val other = otherIdentity()
        assertNotEquals(rig.identity?.leaf, other.leaf)
        rig.beforeInputs = { if (rig.inputReads.get() >= 1) rig.identity = other }
        return other
    }

    private fun assertIntact() {
        assertNotEquals(LinkState.REVOKED, rig.link.state.value.state, "no route")
        assertFalse(rig.wiring.flag.isSet(), "no revoked flag")
        assertTrue(rig.tokens.load() is TokenLoad.Present, "the token kept")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "the trust record kept")
    }

    private fun awaitLine(part: String) {
        val until = System.nanoTime() + WAIT_NANOS
        while (rig.logLines.none { part in it } && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(rig.logLines.any { part in it }) { "no line with $part" }
    }

    private fun otherIdentity(): LinkIdentity {
        val leaf =
            HeldCertificate
                .Builder()
                .commonName("device-b")
                .signedBy(rig.tls.deviceCa)
                .validityInterval(rig.tls.start.toEpochMilli(), rig.tls.notAfter.toEpochMilli())
                .build()
        return LinkIdentity(DeviceKeyManager("wf-identity-b", listOf(leaf.certificate), leaf.keyPair.private))
    }

    private companion object {
        const val CLOSE_REVOKED = 4403
        const val WAIT_NANOS = 5_000_000_000L
        const val POLL_MS = 20L
    }
}
