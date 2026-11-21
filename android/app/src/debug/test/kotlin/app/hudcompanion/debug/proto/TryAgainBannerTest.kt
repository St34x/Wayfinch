// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.service.LINK_RETRY_FLOOR_MS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * T1.376b R3-4: which action banner Home shows (`tryKind`), and R3-5 / review T1.411 I-3: the Try again guard keeps
 * the button disabled until the attempt returned and the link's floor ended after it, then reports the attempt as
 * settled until the link comes up. Planted negatives: show the offline banner before 30 s -> red; enable the button
 * at the attempt's return (no floor) -> red.
 */
class TryAgainBannerTest {
    private fun ui(
        status: LinkStatus,
        available: Boolean = true,
        revoked: Boolean = false,
    ) = ProtoUi(available = available, link = status, revoked = revoked)

    private val down = LinkStatus(LinkState.NO_CONNECTION, started = true)

    @Test
    fun `lapsed states show at once with the service running`() {
        for (state in listOf(LinkState.REENROL, LinkState.ACCESS_DENIED)) {
            assertEquals(TryKind.LAPSED, tryKind(ui(LinkStatus(state, started = true)), true, true, 0), "$state")
        }
    }

    @Test
    fun `down shows offline only after 30 s`() {
        assertNull(tryKind(ui(down), true, true, DOWN_MS - 1))
        assertEquals(TryKind.OFFLINE, tryKind(ui(down), true, true, DOWN_MS))
    }

    @Test
    fun `no running service shows not running after 30 s, a fault or refused plan shows the fault banner`() {
        assertNull(tryKind(ui(LinkStatus()), true, false, DOWN_MS - 1))
        assertEquals(TryKind.NOT_RUNNING, tryKind(ui(LinkStatus()), true, false, DOWN_MS))
        val refused = LinkStatus(refused = RefuseReason.NO_IDENTITY, started = true)
        assertEquals(TryKind.FAULT, tryKind(ui(refused), true, true, DOWN_MS))
        assertEquals(TryKind.FAULT, tryKind(ui(down, available = false), true, true, DOWN_MS))
    }

    @Test
    fun `nothing with the wish off, connected, revoked, update needed or connected elsewhere`() {
        val hour = TimeUnit.HOURS.toMillis(1)
        assertNull(tryKind(ui(LinkStatus(LinkState.REENROL, started = true)), false, true, hour), "wish off")
        assertNull(tryKind(ui(LinkStatus(connected = true, started = true)), true, true, hour), "connected")
        assertNull(tryKind(ui(down, revoked = true), true, true, hour), "revoked")
        for (state in listOf(LinkState.REVOKED, LinkState.UPDATE_APP, LinkState.CONNECTED_ELSEWHERE)) {
            assertNull(tryKind(ui(LinkStatus(state, started = true)), true, true, hour), "$state")
        }
    }

    @Test
    fun `the guard holds the button until the floor after the attempt returned, then reports it settled`() {
        val queued = mutableListOf<Runnable>()
        var now = 0L
        val guard = TryAgain(Executor { queued += it }) { now }
        var done = 0
        assertTrue(guard.tap({}) { done++ })
        assertTrue(guard.busy(), "busy while the attempt runs")
        assertFalse(guard.tap({}) { done++ }, "a second tap while it runs")
        now = TimeUnit.SECONDS.toNanos(TAKES_S) // the attempt takes 3 s; the floor starts when it returns
        queued.removeAt(0).run()
        assertEquals(1, done)
        assertEquals(LINK_RETRY_FLOOR_MS, guard.leftMs())
        now += TimeUnit.MILLISECONDS.toNanos(LINK_RETRY_FLOOR_MS - 1)
        assertTrue(guard.busy(), "enabled inside the link's floor")
        assertFalse(guard.settled())
        assertFalse(guard.tap({}) { done++ })
        now += TimeUnit.MICROSECONDS.toNanos(HALF_MS_US)
        assertTrue(guard.busy())
        assertEquals(1, guard.leftMs(), "half a millisecond left must wait 1 ms, not 0 (a redraw at 0 never comes)")
        now += TimeUnit.MICROSECONDS.toNanos(HALF_MS_US)
        assertFalse(guard.busy())
        assertTrue(guard.settled(), "the tried attempt is reported")
        guard.forget()
        assertFalse(guard.settled(), "the link came up")
        assertTrue(guard.tap({}) { done++ })
        assertEquals(1, queued.size)
    }

    @Test
    fun `an attempt that throws still ends and starts the floor`() {
        val guard = TryAgain(Executor { it.run() }) { 0L }
        var done = 0
        assertTrue(guard.tap({ error("the link threw") }) { done++ })
        assertEquals(1, done)
        assertTrue(guard.busy())
    }

    private companion object {
        const val TAKES_S = 3L
        const val HALF_MS_US = 500L
    }
}
