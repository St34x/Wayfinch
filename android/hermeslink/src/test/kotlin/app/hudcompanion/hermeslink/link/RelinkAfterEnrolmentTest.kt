// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * T1.23e "A new link after a re-enrolment", over the real `RevokeWiring` on `FakePrefs`: a revoked link object stays
 * `REVOKED` after the flag on disk is cleared, and only a new `HermesLink` over the same preferences and token store
 * connects.
 */
class RelinkAfterEnrolmentTest {
    @TempDir
    lateinit var dir: File

    private val rig by lazy { LinkRig(dir) }
    private val links = mutableListOf<HermesLink>()

    @AfterEach
    fun tearDown() {
        links.forEach { link -> thread(isDaemon = true, name = "relink-stop") { link.stop() }.join(STOP_MS) }
        rig.close()
    }

    /** A new link as the owner of the link builds it after `Stored`: the same preferences, token and trust stores. */
    private fun newLink(): HermesLink {
        val inputs = { LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }
        val wiring = RevokeWiring(rig.prefs.prefs, rig.tokens, RevocationLog { })
        val parts = LinkParts(LinkSource(inputs, rig.tls.planner()), wiring, Frames.hello, SessionLog { })
        val timing = LinkTiming(rig.nanos::get, { 0.0 }, rig.waits, Dispatchers.Default)
        return HermesLink(parts, timing).also { links += it }
    }

    @Test
    fun `after a revocation and a true flag clear the same link stays REVOKED and a new link connects once`() {
        rig.revoke()
        rig.link.start()
        rig.waitForState(LinkState.REVOKED)
        rig.tls.taken()
        assertTrue(rig.wiring.clearAfterNewEnrolment(NEW_IDENTITY), "the re-enrolment cleared the flag")
        assertTrue(rig.tokens.save(NEW_TOKEN))
        rig.stopWithin()
        rig.link.start()
        Thread.sleep(QUIET_MS)
        val after = rig.link.state.value.state to rig.tls.dnsCalls.get()
        assertEquals(LinkState.REVOKED to 1, after, "the same object stays REVOKED after stop and start, no connect")
        assertEquals(1, rig.tls.server.requestCount, "no request from the revoked object")
        rig.script { }
        newLink().start()
        val request = rig.tls.taken()
        assertEquals(listOf("Bearer ${NEW_TOKEN.value}"), request.headers.values("Authorization"))
        assertEquals(null, rig.tls.server.takeRequest(QUIET_MS, TimeUnit.MILLISECONDS), "one connect only")
        assertEquals(2, rig.tls.server.requestCount)
    }

    private companion object {
        const val STOP_MS = 5_000L
        const val QUIET_MS = 300L
        val NEW_IDENTITY = "c".repeat(64)
        val NEW_TOKEN = Token("relink-new-token-4b2a")
    }
}
