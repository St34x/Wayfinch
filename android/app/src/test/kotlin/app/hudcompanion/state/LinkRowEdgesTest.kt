// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.DENIED_IN_ROW_REFUSED
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * QA edges of the Hermes row for T1.393 (UX-LINK-30..37, UX-LINK-39, UX-LINK-43, `20-flows-link.md` section 3): the
 * 30 s edge of "Connecting…", a hop or a stale `403` count that must not mask a state that speaks for itself, the
 * third unmarked `403` at and past its edge, and an outage walked the way a user sees it.
 */
class LinkRowEdgesTest {
    private val hops: List<LinkHop?> = listOf<LinkHop?>(null) + LinkHop.entries

    @Test
    fun `thirty seconds is the edge - just under reads connecting, at it and after read the hop`() {
        listOf(LinkRowState.UNREACHABLE, LinkRowState.DNS).forEach { row ->
            assertEquals(LinkRowState.CONNECTING, row.settled(Duration.ZERO), "$row at 0")
            assertEquals(
                LinkRowState.CONNECTING,
                row.settled(Duration.ofSeconds(29).plusMillis(999)),
                "$row at 29.999 s",
            )
            assertEquals(row, row.settled(Duration.ofSeconds(30)), "$row at 30 s")
            assertEquals(row, row.settled(Duration.ofDays(30)), "$row after a long outage")
            assertEquals(LinkRowState.CONNECTING, row.settled(Duration.ofSeconds(-5)), "$row: a clock step back")
            assertEquals(row, row.settled(Duration.ofSeconds(31)), "$row at 31 s")
        }
    }

    @Test
    fun `settled never turns a row into another hop and shows every other row at once`() {
        val settling = setOf(LinkRowState.UNREACHABLE, LinkRowState.DNS)
        LinkRowState.entries.forEach { row ->
            listOf(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(-1), Duration.ofSeconds(60)).forEach {
                val shown = row.settled(it)
                assertEquals(shown, shown.settled(it), "$row at $it: settling twice differs")
                if (row !in settling) assertEquals(row, shown, "$row at $it")
                if (row in settling) {
                    assertTrue(shown == row || shown == LinkRowState.CONNECTING, "$row at $it: $shown")
                }
            }
        }
    }

    @Test
    fun `the third unmarked 403 in a row is refused at its edge and past it, the first two and a stray count not`() {
        val reads =
            listOf(-1, 0, 1, 2, DENIED_IN_ROW_REFUSED, DENIED_IN_ROW_REFUSED + 1, Int.MAX_VALUE).map {
                it to live(denied(it))
            }
        val expected =
            reads.map { (n, _) -> if (n >= DENIED_IN_ROW_REFUSED) LinkRowState.REFUSED else LinkRowState.UNREACHABLE }
        assertEquals(expected, reads.map { it.second }, "$reads")
        hops.forEach { hop ->
            assertEquals(LinkRowState.REFUSED, live(denied(DENIED_IN_ROW_REFUSED, hop)), "denied 3 with hop $hop")
            assertEquals(LinkRowState.UNREACHABLE, live(denied(2, hop)), "denied 2 with hop $hop")
        }
    }

    @Test
    fun `a hop or a count never masks a state that speaks for itself`() {
        hops.forEach { hop ->
            (0..DENIED_IN_ROW_REFUSED + 1).forEach { n ->
                val tag = "hop $hop denied $n"
                assertEquals(LinkRowState.REFUSED, live(status(LinkState.REENROL, hop, n)), tag)
                assertEquals(LinkRowState.UPDATE, live(status(LinkState.UPDATE_APP, hop, n)), tag)
                assertEquals(LinkRowState.ELSEWHERE, live(status(LinkState.CONNECTED_ELSEWHERE, hop, n)), tag)
                assertEquals(LinkRowState.NOT_ENROLLED, live(status(LinkState.REVOKED, hop, n)), tag)
            }
        }
    }

    @Test
    fun `a stale count or hop never shows on a row that is up, stopped, not running, faulted or not enrolled`() {
        val stale = status(LinkState.ACCESS_DENIED, LinkHop.DENIED, DENIED_IN_ROW_REFUSED)
        assertEquals(LinkRowState.UP, live(stale.copy(connected = true)))
        assertEquals(LinkRowState.FAULT, live(stale.copy(fault = LinkFault.FLAG_UNREADABLE)))
        assertEquals(LinkRowState.NOT_RUNNING, live(stale.copy(started = false)))
        assertEquals(LinkRowState.NOT_RUNNING, linkRowState(EnrolState.ENROLLED, true, false, stale))
        assertEquals(LinkRowState.STOPPED, linkRowState(EnrolState.ENROLLED, false, true, stale))
        EnrolState.entries.filter { it != EnrolState.ENROLLED }.forEach {
            assertEquals(LinkRowState.NOT_ENROLLED, linkRowState(it, true, true, stale), "$it")
        }
    }

    @Test
    fun `the cards a hop reads never say connecting and never offer to trust a server`() {
        val hopRows =
            listOf(
                LinkRowState.NO_NETWORK,
                LinkRowState.PORTAL,
                LinkRowState.DNS,
                LinkRowState.UNREACHABLE,
                LinkRowState.BUSY,
                LinkRowState.UNVERIFIED,
                LinkRowState.ELSEWHERE,
            )
        hopRows.forEach { row ->
            val keys = listOfNotNull(row.word, row.line1, row.line2)
            assertFalse(keys.any { it.contains("connecting") }, "$row: $keys")
            assertFalse(keys.any { it.contains("trust") || it.contains("tap_retry") }, "$row: $keys")
            assertEquals("app_home_link_not_connected", row.word, "$row is not the refused card")
        }
        assertEquals(hopRows.size, hopRows.map { it.line1 }.toSet().size, "two hops share a first line")
    }

    @Test
    fun `an outage walked as a user sees it - connecting for 30 s, then the hop, a refusal at once on the third`() {
        val outage = status(LinkState.NO_CONNECTION, LinkHop.UNREACHABLE, 0)
        val timeline = listOf(0L, 10L, 29L, 30L, 120L).map { live(outage).settled(Duration.ofSeconds(it)) }
        val unreachable = LinkRowState.UNREACHABLE
        val connecting = LinkRowState.CONNECTING
        assertEquals(listOf(connecting, connecting, connecting, unreachable, unreachable), timeline)
        val first = live(denied(1)).settled(Duration.ofSeconds(5))
        val second = live(denied(2)).settled(Duration.ofSeconds(5))
        val third = live(denied(DENIED_IN_ROW_REFUSED)).settled(Duration.ofSeconds(5))
        assertEquals(listOf(connecting, connecting), listOf(first, second), "1st and 2nd read as an outage")
        assertEquals(LinkRowState.REFUSED, third, "the 3rd shows at once, not after 30 s")
        assertEquals("app_home_link_not_accepted", third.word)
        assertEquals("app_link_row_tap_retry", third.line2)
        val offline = live(status(LinkState.NO_CONNECTION, LinkHop.NO_NETWORK, 0))
        val unverified = live(status(LinkState.NO_CONNECTION, LinkHop.UNVERIFIED, 0))
        assertEquals(LinkRowState.UNVERIFIED, unverified.settled(Duration.ZERO))
        assertEquals(LinkRowState.NO_NETWORK, offline.settled(Duration.ZERO))
        val denied = status(LinkState.NO_CONNECTION, LinkHop.DENIED, DENIED_IN_ROW_REFUSED)
        assertNotEquals(LinkRowState.REFUSED, live(denied))
    }

    private fun status(
        state: LinkState,
        hop: LinkHop?,
        denied: Int,
    ) = LinkStatus(state, started = true, hop = hop, deniedInRow = denied)

    private fun denied(
        n: Int,
        hop: LinkHop? = LinkHop.DENIED,
    ) = status(LinkState.ACCESS_DENIED, hop, n)

    private fun live(status: LinkStatus) = linkRowState(EnrolState.ENROLLED, wish = true, serviceRunning = true, status)
}
