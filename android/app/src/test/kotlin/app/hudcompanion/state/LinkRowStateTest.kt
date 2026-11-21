// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.381a (HR-* of `20-flows-link.md` section 3; CODE-DIFF 19, 37, 39; H-07, H-08; rule L6): every enrolment x wish x
 * service-running x link status maps to one row, and "Connecting…" only while a started link arms its next attempt.
 */
class LinkRowStateTest {
    @Test
    fun `an enrolled, wanted and running link maps its state, start and connection to one row`() {
        val table =
            LinkState.entries.flatMap { state ->
                listOf(
                    Triple(state, false, false) to notStarted(state),
                    Triple(state, true, false) to started(state),
                    Triple(state, false, true) to connected(state),
                    Triple(state, true, true) to connected(state),
                )
            }
        table.forEach { (key, row) ->
            val (state, started, connected) = key
            val status = LinkStatus(state, connected = connected, started = started)
            assertEquals(row, live(status), "$state started=$started connected=$connected")
        }
    }

    @Test
    fun `Connecting only while a started link with no connection and no error retries by itself`() {
        everyCase().forEach { case ->
            val s = case.status
            val retries =
                case.enrol == EnrolState.ENROLLED && case.wish && case.running && s.started && !s.connected &&
                    s.state == LinkState.NO_CONNECTION && s.refused == null && s.fault == null
            assertEquals(retries, case.row() == LinkRowState.CONNECTING, "$case")
        }
    }

    @Test
    fun `no enrolment or a revoke the link learned first always reads not enrolled`() {
        everyCase()
            .filter { it.enrol != EnrolState.ENROLLED || it.status.state == LinkState.REVOKED }
            .also {
                assertTrue(it.size > EnrolState.entries.size)
            }.forEach { assertEquals(LinkRowState.NOT_ENROLLED, it.row(), "$it") }
    }

    @Test
    fun `the wish off reads stopped whatever the link reported`() {
        enrolledCases().filter { !it.wish }.forEach { assertEquals(LinkRowState.STOPPED, it.row(), "$it") }
    }

    @Test
    fun `no running service reads not running, never the stale status it left`() {
        enrolledCases().filter { it.wish && !it.running }.forEach {
            assertEquals(LinkRowState.NOT_RUNNING, it.row(), "$it")
        }
    }

    @Test
    fun `a store fault or a refused plan reads fault, also while started, connected or armed`() {
        enrolledCases()
            .filter { it.wish && it.running && (it.status.refused != null || it.status.fault != null) }
            .forEach { assertEquals(LinkRowState.FAULT, it.row(), "$it") }
        val unreadable = LinkStatus(fault = LinkFault.FLAG_UNREADABLE) // HermesLink.start: halted, not started
        assertEquals(LinkRowState.FAULT, live(unreadable))
        RefuseReason.entries.forEach {
            assertEquals(
                LinkRowState.FAULT,
                live(LinkStatus(refused = it, started = true)),
            )
        }
    }

    @Test
    fun `the hold after 4409 reads elsewhere, and 401, the third 403 in a row and 4400 keep their own rows`() {
        assertEquals(LinkRowState.ELSEWHERE, live(LinkStatus(LinkState.CONNECTED_ELSEWHERE, started = true)))
        assertEquals(LinkRowState.REFUSED, live(LinkStatus(LinkState.REENROL, started = true)))
        assertEquals(LinkRowState.REFUSED, live(LinkStatus(LinkState.ACCESS_DENIED, started = true, deniedInRow = 3)))
        assertEquals(LinkRowState.UPDATE, live(LinkStatus(LinkState.UPDATE_APP, started = true)))
    }

    private fun notStarted(state: LinkState) =
        if (state == LinkState.REVOKED) LinkRowState.NOT_ENROLLED else LinkRowState.NOT_RUNNING

    private fun started(state: LinkState) =
        when (state) {
            LinkState.NO_CONNECTION -> LinkRowState.CONNECTING
            LinkState.ACCESS_DENIED -> LinkRowState.UNREACHABLE
            LinkState.REENROL -> LinkRowState.REFUSED
            LinkState.CONNECTED_ELSEWHERE -> LinkRowState.ELSEWHERE
            LinkState.UPDATE_APP -> LinkRowState.UPDATE
            LinkState.REVOKED -> LinkRowState.NOT_ENROLLED
        }

    private fun connected(state: LinkState) =
        if (state == LinkState.REVOKED) LinkRowState.NOT_ENROLLED else LinkRowState.UP

    private fun live(status: LinkStatus) = linkRowState(EnrolState.ENROLLED, wish = true, serviceRunning = true, status)

    private fun enrolledCases() =
        everyCase().filter { it.enrol == EnrolState.ENROLLED && it.status.state != LinkState.REVOKED }
}

/** One input of [linkRowState]. */
internal data class RowCase(
    val enrol: EnrolState,
    val wish: Boolean,
    val running: Boolean,
    val status: LinkStatus,
) {
    fun row(): LinkRowState = linkRowState(enrol, wish, running, status)
}

private val FLAGS = listOf(false, true)

/** Every enrolment state x wish x service-running x link status (state, connected, started, refusal, fault). */
internal fun everyCase(): List<RowCase> {
    val errors =
        (listOf(null) + RefuseReason.entries).flatMap { r ->
            (listOf(null) + LinkFault.entries).map { r to it }
        }
    val flags = FLAGS.flatMap { connected -> FLAGS.map { started -> connected to started } }
    val statuses =
        LinkState.entries.flatMap { state ->
            flags.flatMap { (connected, started) ->
                errors.map { (refused, fault) -> LinkStatus(state, connected, refused, fault, started) }
            }
        }
    val apps = EnrolState.entries.flatMap { e -> flags.map { (wish, running) -> Triple(e, wish, running) } }
    return apps.flatMap { (enrol, wish, running) -> statuses.map { RowCase(enrol, wish, running, it) } }
}
