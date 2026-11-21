// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.377b R4-5: the service and link ring lines are a kind and a small number from closed enums, written once per
 * event with the time the event happened, and a sink that fails never reaches the caller.
 */
class ServiceLogTest {
    private data class Line(
        val kind: RingKind,
        val code: Int,
        val at: Long,
    )

    private val lines = mutableListOf<Line>()
    private var now = 1_000L
    private val log = ServiceLog({ kind, code, at -> lines += Line(kind, code, at) }, { now })

    @Test
    fun `a service start writes one SERVICE_START with the code of its source`() {
        StartCode.entries.forEach { log.serviceStart(it) }
        assertEquals(listOf(0, 1, 2, 3), lines.map { it.code })
        assertEquals(List(4) { RingKind.SERVICE_START }, lines.map { it.kind })
    }

    @Test
    fun `a service stop writes one SERVICE_STOP with the code of its reason`() {
        StopCode.entries.forEach { log.serviceStop(it) }
        assertEquals(listOf(0, 1, 2, 3, 4), lines.map { it.code })
        assertEquals(List(5) { RingKind.SERVICE_STOP }, lines.map { it.kind })
    }

    @Test
    fun `a link coming up writes LINK_UP and a drop LINK_DOWN, both with the state ordinal`() {
        log.link(LinkChange(up = true, state = LinkState.NO_CONNECTION))
        log.link(LinkChange(up = false, state = LinkState.REVOKED))
        assertEquals(
            listOf(Line(RingKind.LINK_UP, 0, 1_000L), Line(RingKind.LINK_DOWN, 5, 1_000L)),
            lines,
        )
    }

    @Test
    fun `the start and stop codes are the ordinals of these names, so a reorder turns this red`() {
        assertEquals(listOf("LINK", "ENROL", "RESTART", "STOP"), StartCode.entries.map { it.name })
        assertEquals(listOf("SYSTEM", "IDLE", "STOP", "REFUSED", "ENDED"), StopCode.entries.map { it.name })
    }

    @Test
    fun `the state codes are pinned so that reordering the enum turns this red`() {
        val expected =
            listOf("NO_CONNECTION", "ACCESS_DENIED", "REENROL", "CONNECTED_ELSEWHERE", "UPDATE_APP", "REVOKED")
        assertEquals(expected, LinkState.entries.map { it.name })
        LinkState.entries.forEach { log.link(LinkChange(up = false, state = it)) }
        assertEquals(listOf(0, 1, 2, 3, 4, 5), lines.map { it.code })
    }

    @Test
    fun `the time is the time of the event, not of the delayed write`() {
        val queued = mutableListOf<Runnable>()
        val delayed = ServiceLog({ kind, code, at -> lines += Line(kind, code, at) }, { now }, { queued += it })
        delayed.serviceStart(StartCode.LINK)
        now = 9_000L
        assertEquals(emptyList<Line>(), lines, "written before the executor ran")
        queued.forEach { it.run() }
        assertEquals(listOf(Line(RingKind.SERVICE_START, 0, 1_000L)), lines)
    }

    @Test
    fun `a sink that throws never reaches the caller and the next line is still written`() {
        var calls = 0
        val failing = ServiceLog({ _, _, _ -> if (calls++ == 0) error("disk full") }, { now })
        failing.serviceStart(StartCode.LINK)
        failing.serviceStop(StopCode.IDLE)
        assertEquals(2, calls)
    }

    @Test
    fun `the closed kinds are exactly the four of the task`() {
        assertEquals(listOf("SERVICE_START", "SERVICE_STOP", "LINK_UP", "LINK_DOWN"), RingKind.entries.map { it.name })
    }
}
