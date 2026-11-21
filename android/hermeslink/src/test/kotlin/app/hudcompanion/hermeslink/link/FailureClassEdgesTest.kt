// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.state.LinkCodes
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkEvents
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.LinkStates
import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.hermeslink.link.state.Next
import app.hudcompanion.hermeslink.link.state.StateFixture
import app.hudcompanion.hermeslink.link.state.upgrade
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.UnknownHostException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * QA edges of T1.393 on the pure parts (task text: UX-LINK-30, UX-LINK-27, ARC-2, INV-2): the `403` run against a
 * revoke mark, the network view against answers the server gave, `Unreached` with a hop the cause chain never builds,
 * and a response that wins over any cause.
 */
class FailureClassEdgesTest {
    private val unmarked = upgrade(HTTP_FORBIDDEN, MARKED, "text/plain")
    private val marked = upgrade(HTTP_FORBIDDEN, MARKED)

    private fun status(
        f: StateFixture,
        events: List<LinkEvent>,
    ): List<LinkStatus> {
        val start = LinkStatus(started = true)
        val run = events.runningFold(start) { s, e -> s.after(f.states.on(e), e, LinkNetwork.VALIDATED) }
        return run.drop(1)
    }

    @Test
    fun `a revoke mark after two unmarked 403 revokes at once and ends the run`() {
        val f = StateFixture()
        val run = status(f, listOf(unmarked, unmarked, marked))
        assertEquals(listOf(1, 2, 0), run.map { it.deniedInRow })
        assertEquals(LinkState.REVOKED, run.last().state)
        assertNull(run.last().hop, "the marked 403 is not a hop")
        assertTrue(f.flag.isSet(), "the mark revoked")
        assertEquals(1, f.hookRuns.get(), "the wipe ran once")
        assertEquals(LinkState.REVOKED, f.states.state)
    }

    @Test
    fun `only the mark revokes - three unmarked 403 never do, a mark on the fourth does`() {
        val f = StateFixture()
        repeat(DENIED_IN_ROW_REFUSED + 1) { assertFalse(f.states.on(unmarked).revoked) }
        assertTrue(f.nothingRan())
        assertTrue(f.states.on(LinkEvent.Closed(CLOSE_REVOKED)).revoked)
        assertTrue(f.flag.isSet())
    }

    @Test
    fun `the network view changes no hop of an answer the server gave and never hides a revoke`() {
        val answers =
            listOf(
                unmarked,
                marked,
                upgrade(HTTP_UNAUTHORIZED),
                upgrade(HTTP_UNAVAILABLE),
                upgrade(HTTP_TOO_MANY),
                LinkEvent.Closed(CLOSE_REVOKED),
                LinkEvent.Closed(CLOSE_UNAUTHORIZED),
                LinkEvent.Closed(CLOSE_UNSUPPORTED),
                LinkEvent.Closed(CLOSE_REPLACED),
                LinkEvent.Closed(CLOSE_SUPERSEDED),
                LinkEvent.Closed(CLOSE_GOING_AWAY),
            )
        answers.forEach { event ->
            val onValidated = LinkCodes.hop(event, LinkNetwork.VALIDATED)
            LinkNetwork.entries.forEach { net ->
                assertEquals(onValidated, LinkCodes.hop(event, net), "$event on $net")
            }
        }
        val revokes = listOf(marked, LinkEvent.Closed(CLOSE_REVOKED))
        revokes.forEach { event ->
            LinkNetwork.entries.forEach { net ->
                assertNull(LinkCodes.hop(event, net), "a revoke is no hop on $net")
                assertTrue(LinkCodes.decide(event).revoked, "$event still revokes")
            }
        }
    }

    @Test
    fun `an Unreached event of any hop backs off, never revokes, runs nothing and leaves the attempts open`() {
        LinkHop.entries.forEach { hop ->
            val f = StateFixture()
            repeat(UNREACHED_RUNS) {
                val decision = f.states.on(LinkEvent.Unreached(hop))
                assertEquals(LinkState.NO_CONNECTION, decision.state, "$hop")
                assertTrue(decision.next is Next.Backoff, "$hop: ${decision.next}")
                assertFalse(decision.revoked, "$hop")
            }
            assertTrue(f.nothingRan(), "$hop ran the sequence or a hook")
            assertTrue(f.states.mayConnect(), "$hop stopped the attempts")
            assertEquals(LinkState.NO_CONNECTION, f.states.state)
        }
    }

    @Test
    fun `an Unreached event names its own hop on a validated network and yields to the network view`() {
        LinkHop.entries.forEach { hop ->
            val event = LinkEvent.Unreached(hop)
            assertEquals(hop, LinkCodes.hop(event, LinkNetwork.VALIDATED), "$hop")
            assertEquals(LinkHop.PORTAL, LinkCodes.hop(event, LinkNetwork.PORTAL), "$hop on a portal")
            assertEquals(LinkHop.NO_NETWORK, LinkCodes.hop(event, LinkNetwork.NONE), "$hop offline")
        }
    }

    @Test
    fun `a run of Unreached events of any hop never leaves NO_CONNECTION, so no refused row can follow`() {
        LinkHop.entries.forEach { hop ->
            val run = status(StateFixture(), List(DENIED_IN_ROW_REFUSED + 2) { LinkEvent.Unreached(hop) })
            run.forEach { assertEquals(LinkState.NO_CONNECTION, it.state, "$hop") }
            run.forEach { assertFalse(it.connected || it.isError, "$hop") }
        }
    }

    @Test
    fun `an answer wins over any cause - a marked 403 revokes whatever exception came with it`() {
        val causes = listOf(UnknownHostException("x"), SSLPeerUnverifiedException("x"), RuntimeException("x"))
        causes.forEach { cause ->
            val event = LinkEvents.failure(cause, response(HTTP_FORBIDDEN, "application/json", MARKED))
            assertTrue(event is LinkEvent.Refused, "$cause: $event")
            assertTrue(LinkCodes.decide(event).revoked, "$cause: the mark is the signal")
            val plain = LinkEvents.failure(cause, response(HTTP_FORBIDDEN, "text/plain", MARKED))
            assertFalse(LinkCodes.decide(plain).revoked, "$cause: unmarked")
            assertEquals(LinkHop.DENIED, LinkCodes.hop(plain), "$cause: the status, not the cause, names the hop")
            val busy = LinkEvents.failure(cause, response(HTTP_UNAVAILABLE, "text/plain", ""))
            assertEquals(LinkHop.BUSY, LinkCodes.hop(busy), "$cause")
        }
    }

    @Test
    fun `a cause that names a hop with no response never reaches a revocation decision`() {
        val dns = LinkEvents.failure(UnknownHostException("x"), null)
        val trust = LinkEvents.failure(SSLPeerUnverifiedException("x"), null)
        listOf(dns, trust).forEach {
            assertTrue(it is LinkEvent.Unreached, "$it")
            assertFalse(LinkCodes.decide(it).revoked)
            assertNotRevokedAfterManyRuns(it)
        }
    }

    private fun assertNotRevokedAfterManyRuns(event: LinkEvent) {
        val f = StateFixture()
        val states: LinkStates = f.states
        repeat(UNREACHED_RUNS) { assertFalse(states.on(event).revoked) }
        assertTrue(f.nothingRan())
    }

    private fun response(
        code: Int,
        contentType: String,
        body: String,
    ): Response =
        Response
            .Builder()
            .request(Request.Builder().url("https://server.example/ws").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("m")
            .header("Content-Type", contentType)
            .body(body.toResponseBody(contentType.toMediaType()))
            .build()

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_TOO_MANY = 429
        const val HTTP_UNAVAILABLE = 503
        const val CLOSE_GOING_AWAY = 1001
        const val CLOSE_UNSUPPORTED = 4400
        const val CLOSE_UNAUTHORIZED = 4401
        const val CLOSE_REVOKED = 4403
        const val CLOSE_REPLACED = 4409
        const val CLOSE_SUPERSEDED = 4410
        const val UNREACHED_RUNS = 40
    }
}
