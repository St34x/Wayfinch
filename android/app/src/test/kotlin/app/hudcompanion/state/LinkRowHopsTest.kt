// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * T1.393 (H-08; ARC-2, ARC-8; UX-LINK-30..36, UX-LINK-39, UX-LINK-43): each failure class of a started link reads its
 * own Hermes row, the first and second unmarked `403` read as unreachable and the third in a row as refused, and no
 * class ever reads as not enrolled (the route towards a new enrolment), a fault, up or stopped.
 */
class LinkRowHopsTest {
    @Test
    fun `each failure class of a started link reads its own row`() {
        val table =
            mapOf(
                null to LinkRowState.CONNECTING,
                LinkHop.NO_NETWORK to LinkRowState.NO_NETWORK,
                LinkHop.PORTAL to LinkRowState.PORTAL,
                LinkHop.DNS to LinkRowState.DNS,
                LinkHop.UNREACHABLE to LinkRowState.UNREACHABLE,
                LinkHop.UNVERIFIED to LinkRowState.UNVERIFIED,
                LinkHop.BUSY to LinkRowState.BUSY,
                LinkHop.ELSEWHERE to LinkRowState.ELSEWHERE,
                LinkHop.DENIED to LinkRowState.UNREACHABLE,
            )
        table.forEach { (hop, row) -> assertEquals(row, live(failed(hop)), "$hop") }
        assertEquals(LinkRowState.ELSEWHERE, live(failed(LinkHop.ELSEWHERE, LinkState.CONNECTED_ELSEWHERE)))
    }

    @Test
    fun `no-network, DNS, unreachable, unverified, busy, elsewhere, refused and store fault are distinct rows`() {
        val rows =
            listOf(
                live(failed(LinkHop.NO_NETWORK)),
                live(failed(LinkHop.DNS)),
                live(failed(LinkHop.UNREACHABLE)),
                live(failed(LinkHop.UNVERIFIED)),
                live(failed(LinkHop.BUSY)),
                live(failed(LinkHop.ELSEWHERE, LinkState.CONNECTED_ELSEWHERE)),
                live(failed(LinkHop.DENIED, LinkState.ACCESS_DENIED, denied = 3)),
                live(LinkStatus(started = true, fault = LinkFault.FLAG_UNREADABLE)),
            )
        assertEquals(rows.size, rows.toSet().size, "$rows")
        assertEquals(rows.size, rows.map { it.line1 }.toSet().size, "two classes share a first line: $rows")
    }

    @Test
    fun `the first and second unmarked 403 read unreachable, the third in a row reads refused`() {
        val first = live(failed(LinkHop.DENIED, LinkState.ACCESS_DENIED, denied = 1))
        val second = live(failed(LinkHop.DENIED, LinkState.ACCESS_DENIED, denied = 2))
        val third = live(failed(LinkHop.DENIED, LinkState.ACCESS_DENIED, denied = 3))
        assertEquals(listOf(LinkRowState.UNREACHABLE, LinkRowState.UNREACHABLE), listOf(first, second))
        assertEquals(LinkRowState.REFUSED, third)
        assertEquals(LinkRowState.CONNECTING, first.settled(Duration.ofSeconds(1)), "within 30 s: Connecting…")
        assertEquals(LinkRowState.REFUSED, third.settled(Duration.ZERO), "the refused row shows at once")
    }

    @Test
    fun `no failure class reads not enrolled, a fault, up, stopped or not running`() {
        val never =
            setOf(
                LinkRowState.NOT_ENROLLED,
                LinkRowState.FAULT,
                LinkRowState.UP,
                LinkRowState.STOPPED,
                LinkRowState.NOT_RUNNING,
            )
        val states = LinkState.entries.filter { it != LinkState.REVOKED }
        LinkHop.entries.forEach { hop ->
            states.forEach { state ->
                (0..DENIED_MAX).forEach { n ->
                    val row = live(failed(hop, state, n))
                    assertFalse(row in never, "$hop $state denied=$n: $row")
                }
            }
        }
    }

    @Test
    fun `within 30 s down an unreachable or DNS row reads connecting, every other row shows at once`() {
        val before = HOP_AFTER.minusMillis(1)
        assertEquals(Duration.ofSeconds(HOP_S), HOP_AFTER)
        listOf(LinkRowState.UNREACHABLE, LinkRowState.DNS).forEach {
            assertEquals(LinkRowState.CONNECTING, it.settled(before), "$it")
            assertEquals(it, it.settled(HOP_AFTER), "$it")
        }
        (LinkRowState.entries - setOf(LinkRowState.UNREACHABLE, LinkRowState.DNS)).forEach {
            assertEquals(it, it.settled(Duration.ZERO), "$it")
        }
    }

    @Test
    fun `a fault or a refused plan wins over any class (ARC-8), a welcome over any class`() {
        LinkHop.entries.forEach { hop ->
            val refused = LinkStatus(refused = RefuseReason.NO_IDENTITY, started = true, hop = hop)
            assertEquals(LinkRowState.FAULT, live(refused), "$hop")
            assertEquals(LinkRowState.FAULT, live(LinkStatus(fault = LinkFault.FLAG_UNREADABLE, hop = hop)), "$hop")
            assertEquals(LinkRowState.UP, live(LinkStatus(connected = true, started = true, hop = hop)), "$hop")
        }
    }

    private fun failed(
        hop: LinkHop?,
        state: LinkState = LinkState.NO_CONNECTION,
        denied: Int = 0,
    ) = LinkStatus(state, started = true, hop = hop, deniedInRow = denied)

    private fun live(status: LinkStatus) = linkRowState(EnrolState.ENROLLED, wish = true, serviceRunning = true, status)

    private companion object {
        const val DENIED_MAX = 3
        const val HOP_S = 30L
    }
}
