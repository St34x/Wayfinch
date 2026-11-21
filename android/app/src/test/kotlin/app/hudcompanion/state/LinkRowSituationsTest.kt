// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * Hand-written situations of the Hermes row (state shapes the link really writes, the order of the guards, the wish
 * and the service seen together): each expected row is fixed here from the spec words, not computed from the code.
 */
class LinkRowSituationsTest {
    private val up = LinkStatus(connected = true, started = true) // what `welcome` writes
    private val connecting = LinkStatus(started = true) // an attempt runs or the next wait is armed

    @Test
    fun `wish and service running decide the row for a live connection and for a connecting link`() {
        val table =
            listOf(
                Situation(true, true, up, LinkRowState.UP),
                Situation(false, true, up, LinkRowState.STOPPED), // switched off, the service has not stopped yet
                Situation(false, false, up, LinkRowState.STOPPED),
                Situation(true, false, up, LinkRowState.NOT_RUNNING), // a stale `welcome` of a dead service
                Situation(true, true, connecting, LinkRowState.CONNECTING),
                Situation(false, true, connecting, LinkRowState.STOPPED),
                Situation(false, false, connecting, LinkRowState.STOPPED),
                Situation(true, false, connecting, LinkRowState.NOT_RUNNING),
            )
        table.forEach {
            assertEquals(it.row, linkRowState(EnrolState.ENROLLED, it.wish, it.running, it.status), "$it")
        }
    }

    @Test
    fun `a marked 403 reads not enrolled and the third unmarked 403 in a row not accepted, in every mix`() {
        val marked = LinkStatus(LinkState.REVOKED, started = false)
        val unmarked = LinkStatus(LinkState.ACCESS_DENIED, started = true, deniedInRow = 3)
        mixes().forEach { (wish, running) ->
            assertEquals(LinkRowState.NOT_ENROLLED, linkRowState(EnrolState.ENROLLED, wish, running, marked))
            assertNotEquals(LinkRowState.NOT_ENROLLED, linkRowState(EnrolState.ENROLLED, wish, running, unmarked))
        }
        assertEquals(LinkRowState.REFUSED, linkRowState(EnrolState.ENROLLED, true, true, unmarked))
        val first = unmarked.copy(deniedInRow = 1)
        assertEquals(LinkRowState.UNREACHABLE, linkRowState(EnrolState.ENROLLED, true, true, first), "T1.393")
        assertEquals("app_home_link_not_accepted", LinkRowState.REFUSED.word)
        assertEquals("app_home_link_not_connected", LinkRowState.NOT_ENROLLED.word)
    }

    @Test
    fun `only an enrolled phone shows a link state whatever the link and the wish say`() {
        val healthy = listOf(up, connecting, LinkStatus(LinkState.CONNECTED_ELSEWHERE, started = true))
        val others = EnrolState.entries.filter { it != EnrolState.ENROLLED }
        others.flatMap { enrol -> healthy.map { enrol to it } }.forEach { (enrol, status) ->
            mixes().forEach { (wish, running) ->
                assertEquals(LinkRowState.NOT_ENROLLED, linkRowState(enrol, wish, running, status), "$enrol")
            }
        }
    }

    @Test
    fun `the store read that threw, the revoked flag and an installed identity reach the row in that order`() {
        val reads =
            listOf(
                EnrolRead.Unreadable to LinkRowState.NOT_ENROLLED,
                EnrolRead.Facts(enrolled = true, revoked = true) to LinkRowState.NOT_ENROLLED,
                EnrolRead.Facts(enrolled = false, revoked = true) to LinkRowState.NOT_ENROLLED,
                EnrolRead.Facts(enrolled = false, revoked = false) to LinkRowState.NOT_ENROLLED,
                EnrolRead.Facts(enrolled = true, revoked = false) to LinkRowState.UP,
            )
        reads.forEach { (read, row) ->
            assertEquals(row, linkRowState(enrolState(read), wish = true, serviceRunning = true, status = up), "$read")
        }
        // the wish off must not turn a revoked or unreadable phone into "Off"
        reads.dropLast(1).forEach { (read, _) ->
            assertEquals(LinkRowState.NOT_ENROLLED, linkRowState(enrolState(read), false, false, up), "$read")
        }
    }

    @Test
    fun `the shapes the link writes land on the row the event matrix names`() {
        val shapes =
            listOf(
                LinkStatus(fault = LinkFault.FLAG_UNREADABLE) to LinkRowState.FAULT, // start halted, E18
                LinkStatus(refused = RefuseReason.TRUST_MISSING, started = true) to LinkRowState.FAULT, // armed wait
                LinkStatus(LinkState.CONNECTED_ELSEWHERE, started = true) to LinkRowState.ELSEWHERE, // E06
                LinkStatus(LinkState.UPDATE_APP, started = true) to LinkRowState.UPDATE, // E07, `Stop`
                LinkStatus(LinkState.REENROL, started = true) to LinkRowState.REFUSED, // E05, `WaitForTap`
                LinkStatus(LinkState.REVOKED, fault = LinkFault.PERSIST_FAILED) to LinkRowState.NOT_ENROLLED,
                LinkStatus(LinkState.REVOKED, started = true) to LinkRowState.NOT_ENROLLED,
                LinkStatus() to LinkRowState.NOT_RUNNING, // never started
            )
        shapes.forEach { (status, row) -> assertEquals(row, linkRowState(EnrolState.ENROLLED, true, true, status)) }
    }

    @Test
    fun `a link that was never started is not connecting and not up for any enrolment, wish or service`() {
        val cases = EnrolState.entries.flatMap { enrol -> LinkState.entries.map { enrol to LinkStatus(it) } }
        cases.forEach { (enrol, status) ->
            mixes().forEach { (wish, running) ->
                val row = linkRowState(enrol, wish, running, status)
                assertNotEquals(LinkRowState.CONNECTING, row, "$enrol wish=$wish running=$running ${status.state}")
                assertNotEquals(LinkRowState.UP, row, "$enrol wish=$wish running=$running ${status.state}")
            }
        }
    }

    @Test
    fun `an error never reads connecting or up, started or not, in any link state`() {
        val statuses =
            LinkState.entries.filter { it != LinkState.REVOKED }.flatMap { state ->
                mixes().flatMap { (started, connected) ->
                    RefuseReason.entries.map { LinkStatus(state, connected, refused = it, started = started) } +
                        LinkFault.entries.map { LinkStatus(state, connected, fault = it, started = started) }
                }
            }
        val seen = statuses.map { linkRowState(EnrolState.ENROLLED, true, true, it) }.toSet()
        assertEquals(setOf(LinkRowState.FAULT), seen)
    }

    private fun mixes() = listOf(true, false).flatMap { a -> listOf(true, false).map { b -> a to b } }

    private data class Situation(
        val wish: Boolean,
        val running: Boolean,
        val status: LinkStatus,
        val row: LinkRowState,
    )
}
