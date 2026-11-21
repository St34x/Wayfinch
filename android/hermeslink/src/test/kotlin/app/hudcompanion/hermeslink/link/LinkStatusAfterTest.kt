// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.state.LinkCodes
import app.hudcompanion.hermeslink.link.state.LinkEvent
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkNetwork
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.state.MARKED
import app.hudcompanion.hermeslink.link.state.upgrade
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * T1.393: [after], the status the facade writes for one decided event. The unmarked `403` run counts up to
 * [DENIED_IN_ROW_REFUSED] and holds there, every other event ends it; the class is the event's, the state the
 * decision's (or the one held); the result is never connected and never an error.
 */
class LinkStatusAfterTest {
    private val denied = upgrade(HTTP_FORBIDDEN, MARKED, "text/plain")

    private fun fold(
        events: List<LinkEvent>,
        network: LinkNetwork = LinkNetwork.VALIDATED,
    ): List<LinkStatus> =
        events.runningFold(LinkStatus(started = true)) { s, e -> s.after(LinkCodes.decide(e), e, network) }.drop(1)

    @Test
    fun `the unmarked 403 run counts to three and holds, any other event ends it`() {
        val run = fold(listOf(denied, denied, denied, denied, LinkEvent.Lost, denied))
        assertEquals(listOf(1, 2, 3, 3, 0, 1), run.map { it.deniedInRow })
        assertEquals(listOf(false, false, true, true, false, false), run.map { it.refusedByDenials })
        val closes = fold(listOf(denied, denied, LinkEvent.Closed(CLOSE_SUPERSEDED), denied))
        assertEquals(listOf(1, 2, 0, 1), closes.map { it.deniedInRow }, "a 4410 between ends the run")
    }

    @Test
    fun `the class is the event's on the network view, the state the decision's or the one held`() {
        val run = fold(listOf(denied, LinkEvent.Closed(CLOSE_SUPERSEDED), LinkEvent.Lost))
        val held = listOf(LinkState.ACCESS_DENIED, LinkState.ACCESS_DENIED, LinkState.NO_CONNECTION)
        assertEquals(held, run.map { it.state })
        assertEquals(listOf(LinkHop.DENIED, null, LinkHop.UNREACHABLE), run.map { it.hop })
        assertEquals(LinkHop.NO_NETWORK, fold(listOf(LinkEvent.Lost), LinkNetwork.NONE).single().hop)
        assertNull(fold(listOf(LinkEvent.Closed(CLOSE_REVOKED))).single().hop)
    }

    @Test
    fun `the written status is never connected, never an error and never started by itself`() {
        val events = listOf(denied, LinkEvent.Lost, LinkEvent.Closed(CLOSE_REPLACED), upgrade(HTTP_UNAVAILABLE))
        fold(events).forEach {
            assertFalse(it.connected || it.isError || it.started, "$it")
        }
    }

    private companion object {
        const val HTTP_FORBIDDEN = 403
        const val HTTP_UNAVAILABLE = 503
        const val CLOSE_REVOKED = 4403
        const val CLOSE_REPLACED = 4409
        const val CLOSE_SUPERSEDED = 4410
    }
}
