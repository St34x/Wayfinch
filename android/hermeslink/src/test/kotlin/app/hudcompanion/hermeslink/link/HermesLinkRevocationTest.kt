// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.PrefsRevokedFlagStorage
import app.hudcompanion.hermeslink.link.revoke.WipePending
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration

/** SAT-PL-63, SAT-PL-64, the persist-failure result and the backoff wiring, through the facade over MockWebServer. */
class HermesLinkRevocationTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }

    @AfterEach
    fun tearDown() {
        rig.close()
    }

    @Test
    fun `SAT-PL-63 a set flag at start re-runs the sequence and the server sees zero connects`() {
        PrefsRevokedFlagStorage(rig.prefs.prefs).save("b".repeat(64))
        rig.link.start()
        assertEquals(LinkState.REVOKED, rig.link.state.value.state)
        assertEquals(0, rig.tls.server.requestCount)
        assertEquals(0, rig.tls.dnsCalls.get())
        assertEquals(TokenLoad.Missing, rig.tokens.load(), "step 3 ran again")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "the trust record is kept")
        assertEquals(0, rig.waits.pending())
    }

    @Test
    fun `SAT-PL-63 Revoked persists the flag before step 1 and runs before the link's own state change`() {
        var flagAtStep1: Boolean? = null
        var stateAtStep1: LinkState? = null
        rig.wiring.sequence.register(RevocationStep.STOP_SENDING) {
            flagAtStep1 = rig.wiring.flag.isSet()
            stateAtStep1 = rig.link.state.value.state
        }
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        assertEquals(true, flagAtStep1, "flag persisted before step 1")
        assertNotNull(stateAtStep1)
        assertFalse(stateAtStep1 == LinkState.REVOKED, "the sequence ran before the facade heard the decision")
        assertTrue(rig.wiring.flag.isSet())
        assertEquals(TokenLoad.Missing, rig.tokens.load())
        assertEquals(1, rig.tls.server.requestCount)
        assertEquals(0, rig.waits.pending())
    }

    @Test
    fun `SAT-PL-64 an unreadable flag store gives an error state, no connect and nothing wiped`() {
        rig.prefs.readFails = true
        rig.link.start()
        val state = rig.link.state.value
        assertTrue(state.isError)
        assertEquals(LinkFault.FLAG_UNREADABLE, state.fault)
        assertEquals(0, rig.tls.server.requestCount)
        assertEquals(0, rig.tls.dnsCalls.get())
        assertTrue(rig.tokens.load() is TokenLoad.Present)
        assertTrue(rig.trust.load() is TrustLoad.Trusted)
    }

    @Test
    fun `a failed flag write is visible on the facade and no attempt follows`() {
        rig.prefs.commitResult = false
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        assertEquals(LinkFault.PERSIST_FAILED, rig.link.state.value.fault)
        rig.stopWithin()
        rig.link.start()
        assertEquals(LinkState.REVOKED, rig.link.state.value.state, "REV SF-11: kept after stop and start")
        assertEquals(LinkFault.PERSIST_FAILED, rig.link.state.value.fault)
        assertEquals(1, rig.tls.server.requestCount)
        assertEquals(1, rig.tls.dnsCalls.get())
    }

    @Test
    fun `SEC SF-2 a failed flag commit that Android keeps in memory stays visible after stop and start`() {
        rig.prefs.aosp = true
        rig.prefs.commitResult = false
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        rig.stopWithin()
        rig.link.start()
        assertEquals(LinkFault.PERSIST_FAILED, rig.link.state.value.fault)
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `SEC SF-1 a wipe pending at start counts as a revocation - zero connects, flag written again, token wiped`() {
        WipePending(rig.prefs.prefs).mark()
        rig.link.start()
        assertEquals(LinkState.REVOKED, rig.link.state.value.state)
        assertNull(rig.link.state.value.fault)
        assertEquals(0, rig.tls.dnsCalls.get())
        assertEquals(0, rig.tls.server.requestCount)
        assertTrue(rig.wiring.flag.isSet())
        assertFalse(WipePending(rig.prefs.prefs).isSet())
        assertEquals(TokenLoad.Missing, rig.tokens.load())
        assertTrue(rig.trust.load() is TrustLoad.Trusted)
    }

    @Test
    fun `no identity is an error state, wipes nothing, and the next start connects once it is back`() {
        rig.identity = null
        rig.link.start()
        assertEquals(RefuseReason.NO_IDENTITY, rig.link.state.value.refused)
        assertEquals(0, rig.tls.dnsCalls.get())
        assertEquals(0, rig.tls.server.requestCount)
        assertTrue(rig.tokens.load() is TokenLoad.Present)
        assertTrue(rig.trust.load() is TrustLoad.Trusted)
        assertNull(rig.link.state.value.fault)
        rig.stopWithin()
        rig.identity = rig.tls.identity()
        rig.refuse(503)
        rig.link.start()
        rig.tls.taken()
        rig.waits.awaitDelays(1)
        assertEquals(1, rig.tls.server.requestCount)
    }

    @Test
    fun `every reconnect wait comes from the backoff`() {
        rig.refuse(503)
        rig.refuse(503)
        rig.refuse(429, "Retry-After" to "30")
        rig.link.start()
        repeat(2) { rig.waits.runNext() }
        rig.waits.awaitDelays(3)
        assertEquals(
            listOf(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(30)),
            rig.waits.delays.toList(),
        )
        assertEquals(3, rig.tls.server.requestCount)
    }
}
