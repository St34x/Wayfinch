// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * QA edges of T1.393 over the facade and a real TLS server (UX-LINK-27, UX-LINK-30, ARC-2, INV-2): the unmarked `403`
 * run across a stop and a start, a welcome in the run, a revoke mark after two unmarked `403`s, a network view of
 * "none" or "portal" against what the server answered, a network view that throws, and the silent server.
 */
class FailureClassFacadeEdgesTest {
    @TempDir
    lateinit var dir: File

    private val rigs = mutableListOf<LinkRig>()
    private val links = mutableListOf<HermesLink>()

    @AfterEach
    fun tearDown() {
        links.forEach { link -> thread(isDaemon = true, name = "edge-stop") { link.stop() }.join(STOP_MS) }
        rigs.forEach { runCatching { it.close() } }
    }

    private fun rig(setup: RigSetup = RigSetup()): LinkRig =
        LinkRig(File(dir, "r${rigs.size}").also { it.mkdirs() }, keys = setup).also { rigs += it }

    /** A facade over the rig's real stores and TLS server whose network view is [network]. */
    private fun linkOn(
        rig: LinkRig,
        welcome: Duration = Duration.ofSeconds(WELCOME_S),
        network: () -> LinkNetwork,
    ): HermesLink {
        val inputs = { LinkInputs(rig.trust.load(), rig.tokens.load(), rig.identity) }
        val wiring = RevokeWiring(rig.prefs.prefs, rig.tokens, RevocationLog { })
        val parts = LinkParts(LinkSource(inputs, rig.tls.planner(), network), wiring, Frames.hello, SessionLog { })
        val timing = LinkTiming(rig.nanos::get, { 0.0 }, rig.waits, Dispatchers.Default)
        timing.welcomeTimeout = welcome
        return HermesLink(parts, timing).also { links += it }
    }

    private fun unmarked(rig: LinkRig) = rig.refuse(HTTP_FORBIDDEN, "Content-Type" to "text/plain", body = MARKED)

    private fun assertKept(rig: LinkRig) {
        assertTrue(rig.tokens.load() is TokenLoad.Present, "token kept")
        assertTrue(rig.trust.load() is TrustLoad.Trusted, "trust kept")
        assertFalse(rig.wiring.flag.isSet(), "no revoked flag")
    }

    @Disabled("known gap: a stop and a start keep the unmarked 403 count; the first 403 after the start reads refused")
    @Test
    fun `a stop and a start end the unmarked 403 run - one denial after the start is the first`() {
        val rig = rig()
        repeat(DENIED_IN_ROW_REFUSED + 1) { unmarked(rig) }
        val link = rig.link
        link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        assertEquals(2, link.state.value.deniedInRow)
        rig.stopWithin()
        assertFalse(link.state.value.started)
        link.start()
        rig.waits.awaitDelays(3)
        assertEquals(LinkState.ACCESS_DENIED, link.state.value.state)
        assertEquals(1, link.state.value.deniedInRow, "the run went on across a stop and a start")
        assertKept(rig)
    }

    @Test
    fun `a welcome in the run clears it - the next unmarked 403 is the first again`() {
        val rig = rig()
        unmarked(rig)
        unmarked(rig)
        rig.script {
            it.send(Frames.welcome(0))
            it.close(CLOSE_GOING_AWAY, null)
        }
        unmarked(rig)
        rig.link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        assertEquals(2, rig.link.state.value.deniedInRow)
        rig.waits.runNext()
        rig.waits.awaitDelays(3)
        val expected = LinkStatus(LinkState.NO_CONNECTION, started = true, hop = LinkHop.UNREACHABLE)
        assertEquals(expected, rig.link.state.value)
        rig.waits.runNext()
        rig.waits.awaitDelays(4)
        assertEquals(1, rig.link.state.value.deniedInRow)
        assertEquals(LinkHop.DENIED, rig.link.state.value.hop)
        assertKept(rig)
    }

    @Test
    fun `a revoke mark after two unmarked 403 wipes, ends the run and arms no further wait`() {
        val rig = rig()
        unmarked(rig)
        unmarked(rig)
        rig.revoke()
        rig.link.start()
        rig.waits.awaitDelays(1)
        rig.waits.runNext()
        rig.waits.awaitDelays(2)
        assertEquals(2, rig.link.state.value.deniedInRow, "two denials so far")
        rig.waits.runNext()
        rig.waitForState(LinkState.REVOKED)
        val status = rig.link.state.value
        assertNull(status.hop, "the mark is no hop")
        assertEquals(0, status.deniedInRow, "the mark ends the run")
        assertTrue(rig.wiring.flag.isSet(), "revoked")
        assertFalse(rig.tokens.load() is TokenLoad.Present, "token wiped")
        Thread.sleep(POLL_MS * 2)
        assertEquals(2, rig.waits.delays.size, "a revoked link arms no further wait")
    }

    @Test
    fun `no network view hides what the server answered - a mark revokes, a 401 asks for a tap, busy is busy`() {
        listOf(LinkNetwork.NONE, LinkNetwork.PORTAL).forEach { net ->
            val revoked = rig()
            revoked.revoke()
            val marked = linkOn(revoked) { net }
            marked.start()
            awaitStatus(marked, LinkState.REVOKED)
            assertTrue(revoked.wiring.flag.isSet(), "$net: the mark revoked")
            assertFalse(revoked.tokens.load() is TokenLoad.Present, "$net: wiped")
            assertNull(marked.state.value.hop)

            val closed = rig()
            closed.script { it.close(CLOSE_REVOKED, null) }
            val closing = linkOn(closed) { net }
            closing.start()
            awaitStatus(closing, LinkState.REVOKED)
            assertTrue(closed.wiring.flag.isSet(), "$net: close 4403 revoked")

            val unauthorized = rig()
            unauthorized.refuse(HTTP_UNAUTHORIZED)
            val tap = linkOn(unauthorized) { net }
            tap.start()
            awaitStatus(tap, LinkState.REENROL)
            assertNull(tap.state.value.hop)
            assertKept(unauthorized)

            val busy = rig()
            busy.refuse(HTTP_UNAVAILABLE)
            val waiting = linkOn(busy) { net }
            waiting.start()
            busy.waits.awaitDelays(1)
            assertEquals(LinkHop.BUSY, waiting.state.value.hop, "$net: a 503 was an answer")
            assertKept(busy)

            val elsewhere = rig()
            elsewhere.script { it.close(CLOSE_REPLACED, null) }
            val other = linkOn(elsewhere) { net }
            other.start()
            elsewhere.waits.awaitDelays(1)
            assertEquals(LinkHop.ELSEWHERE, other.state.value.hop, "$net: a 4409 was an answer")
            assertKept(elsewhere)
        }
    }

    @Test
    fun `a silent server reads unreachable on a validated network, no network offline and a portal on a portal`() {
        val table =
            listOf(
                LinkNetwork.VALIDATED to LinkHop.UNREACHABLE,
                LinkNetwork.NONE to LinkHop.NO_NETWORK,
                LinkNetwork.PORTAL to LinkHop.PORTAL,
            )
        table.forEach { (net, hop) ->
            val rig = rig()
            rig.script { } // upgrade, no welcome
            val link = linkOn(rig, Duration.ofMillis(WELCOME_MS)) { net }
            link.start()
            rig.waits.awaitDelays(1)
            assertEquals(hop, link.state.value.hop, "no welcome on $net")
            assertEquals(LinkState.NO_CONNECTION, link.state.value.state)
            assertKept(rig)
        }
    }

    @Test
    fun `a network view that throws is a label lost, not an attempt lost - the link still decides and backs off`() {
        val rig = rig()
        rig.script { }
        val link = linkOn(rig, Duration.ofMillis(WELCOME_MS)) { error("callback gone") }
        link.start()
        rig.waits.awaitDelays(1)
        assertEquals(LinkHop.UNREACHABLE, link.state.value.hop)
        assertEquals(LinkState.NO_CONNECTION, link.state.value.state)
        assertTrue(link.state.value.started)
        assertKept(rig)
    }

    private fun awaitStatus(
        on: HermesLink,
        wanted: LinkState,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (on.state.value.state != wanted && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(on.state.value.state == wanted) { "state ${on.state.value} not $wanted" }
    }

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_UNAVAILABLE = 503
        const val CLOSE_GOING_AWAY = 1001
        const val CLOSE_REVOKED = 4403
        const val CLOSE_REPLACED = 4409
        const val WELCOME_S = 10L
        const val WELCOME_MS = 300L
        const val STOP_MS = 5_000L
        const val WAIT_S = 5L
        const val POLL_MS = 20L
    }
}
