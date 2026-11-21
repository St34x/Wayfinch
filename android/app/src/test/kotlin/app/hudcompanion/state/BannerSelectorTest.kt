// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.state.BannerSelectorTest.Cond.LONG
import app.hudcompanion.state.BannerSelectorTest.Cond.NOTIF
import app.hudcompanion.state.BannerSelectorTest.Cond.OFF
import app.hudcompanion.state.LinkRowState.NOT_ENROLLED
import app.hudcompanion.state.LinkRowState.NOT_RUNNING
import app.hudcompanion.state.LinkRowState.REFUSED
import app.hudcompanion.state.LinkRowState.STOPPED
import app.hudcompanion.state.LinkRowState.UP
import app.hudcompanion.state.LinkRowState.UPDATE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A hand-moved clock for [BannerSelector]. */
internal class FakeBannerClock {
    var now = 0L

    fun advance(ms: Long) {
        now += ms
    }
}

/**
 * Banner priority, one banner at a time, the 5 s gap between text changes (a revoke hides at once) and the 30 s delays
 * on a fake clock (T1.381c; rule L7, UX-PHONE-11/12). The expected order is written out here from
 * `10-phone-screens.md` 7.1, not read from the code.
 */
class BannerSelectorTest {
    /** The raw conditions besides the row state. */
    enum class Cond { LONG, OFF, NOTIF }

    private val clock = FakeBannerClock()
    private val selector = BannerSelector { clock.now }

    private fun facts(
        row: LinkRowState = UP,
        vararg on: Cond,
    ) = BannerFacts(row, LONG in on, OFF in on, NOTIF in on)

    private fun settled(f: BannerFacts): BannerKind? {
        selector.select(f)
        clock.advance(BANNER_DELAY_MS)
        return selector.select(f)
    }

    @Test
    fun `kinds are declared in the priority order of the table`() {
        val table =
            listOf(
                "LAPSED",
                "UPDATE",
                "STOPPED",
                "NOT_RUNNING",
                "LONG_OUTAGE",
                "OFFLINE",
                "NOTIFICATIONS_HIDDEN",
            )
        assertEquals(table, BannerKind.entries.map { it.name })
    }

    @Test
    fun `each kind wins when only it and the kinds below it hold`() {
        val rows =
            listOf(
                facts(REFUSED, LONG, OFF, NOTIF) to BannerKind.LAPSED,
                facts(UPDATE, LONG, OFF) to BannerKind.UPDATE,
                facts(STOPPED, OFF) to BannerKind.STOPPED,
                facts(NOT_RUNNING, LONG, OFF) to BannerKind.NOT_RUNNING,
                facts(UP, LONG, OFF, NOTIF) to BannerKind.LONG_OUTAGE,
                facts(UP, OFF, NOTIF) to BannerKind.OFFLINE,
                facts(UP, NOTIF) to BannerKind.NOTIFICATIONS_HIDDEN,
            )
        for ((f, expected) in rows) {
            val fresh = BannerSelector { clock.now }
            fresh.select(f)
            clock.advance(BANNER_DELAY_MS)
            assertEquals(expected, fresh.select(f), "facts $f")
        }
    }

    @Test
    fun `no condition shows no banner`() {
        assertNull(settled(facts()))
    }

    @Test
    fun `a banner with no earlier banner shows at once`() {
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(facts(UP, NOTIF)))
    }

    @Test
    fun `a higher banner replaces the shown one only after the 5 s gap`() {
        val lapsed = facts(REFUSED, NOTIF)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(facts(UP, NOTIF)))
        clock.advance(1)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(lapsed))
        clock.advance(BANNER_DEBOUNCE_MS - 2)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(lapsed))
        clock.advance(1)
        assertEquals(BannerKind.LAPSED, selector.select(lapsed))
    }

    @Test
    fun `a cleared banner stays and its lower successor replaces it in one change after 5 s`() {
        val lapsed = facts(REFUSED, NOTIF)
        val recovered = facts(UP, NOTIF)
        assertEquals(BannerKind.LAPSED, selector.select(lapsed))
        clock.advance(1_000)
        assertEquals(BannerKind.LAPSED, selector.select(recovered))
        clock.advance(BANNER_DEBOUNCE_MS - 1_001)
        assertEquals(BannerKind.LAPSED, selector.select(recovered))
        clock.advance(1)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(recovered))
    }

    @Test
    fun `a banner that came through the gap stays when nothing else is due`() {
        val recovered = facts(UP, NOTIF)
        selector.select(facts(REFUSED, NOTIF))
        selector.select(recovered)
        clock.advance(BANNER_DEBOUNCE_MS)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(recovered))
        clock.advance(60_000)
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, selector.select(recovered))
    }

    private var lastOut: BannerKind? = null

    private fun call(f: BannerFacts): BannerKind? = selector.select(f).also { lastOut = it }

    /** Runs [steps] calls [stepMs] apart, alternating [first] and [second]; returns the time of each output change. */
    private fun changeTimes(
        first: BannerFacts,
        second: BannerFacts,
        steps: Int,
        stepMs: Long,
    ): List<Long> {
        val times = mutableListOf<Long>()
        repeat(steps) { i ->
            val before = lastOut
            if (call(if (i % 2 == 0) first else second) != before) times += clock.now
            clock.advance(stepMs)
        }
        return times
    }

    private fun assertFiveSecondsApart(times: List<Long>) {
        for ((a, b) in times.zipWithNext()) assertTrue(b - a >= BANNER_DEBOUNCE_MS, "changes at $a and $b")
    }

    @Test
    fun `ten flaps of the lapsed state inside 5 s change the text at most once`() {
        val times = changeTimes(facts(REFUSED, NOTIF), facts(UP, NOTIF), steps = 10, stepMs = 400)
        assertEquals(listOf(0L), times, "text changes (a banner appearing or going away)")
    }

    @Test
    fun `ten flaps over a shown lower banner change the text at most once in 5 s`() {
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, call(facts(UP, NOTIF)))
        clock.advance(BANNER_DEBOUNCE_MS)
        val times = changeTimes(facts(REFUSED, NOTIF), facts(UP, NOTIF), steps = 10, stepMs = 400)
        assertEquals(listOf(BANNER_DEBOUNCE_MS), times, "text changes")
    }

    @Test
    fun `a flap that goes on for a minute never changes the text twice within 5 s`() {
        assertFiveSecondsApart(changeTimes(facts(REFUSED, NOTIF), facts(UP, NOTIF), steps = 150, stepMs = 400))
        assertFiveSecondsApart(changeTimes(facts(STOPPED), facts(UPDATE, OFF), steps = 150, stepMs = 700))
    }

    @Test
    fun `the offline banner shows only after 30 s of continuous offline`() {
        val off = facts(UP, OFF)
        assertNull(selector.select(off))
        clock.advance(BANNER_DELAY_MS - 1)
        assertNull(selector.select(off))
        clock.advance(1)
        assertEquals(BannerKind.OFFLINE, selector.select(off))
    }

    @Test
    fun `a break in the offline condition restarts the 30 s`() {
        val off = facts(UP, OFF)
        selector.select(off)
        clock.advance(BANNER_DELAY_MS - 1)
        selector.select(facts())
        clock.advance(1)
        assertNull(selector.select(off))
        clock.advance(BANNER_DELAY_MS - 1)
        assertNull(selector.select(off))
        clock.advance(1)
        assertEquals(BannerKind.OFFLINE, selector.select(off))
    }

    @Test
    fun `a delayed banner whose condition ended disappears when the 5 s gap is over`() {
        assertEquals(BannerKind.OFFLINE, settled(facts(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, selector.select(facts()))
        clock.advance(BANNER_DEBOUNCE_MS - 1)
        assertEquals(BannerKind.OFFLINE, selector.select(facts()))
        clock.advance(1)
        assertNull(selector.select(facts()))
    }

    @Test
    fun `revoked never yields a banner however long every condition holds`() {
        val revoked = facts(NOT_ENROLLED, LONG, OFF, NOTIF)
        repeat(4) {
            assertNull(selector.select(revoked))
            clock.advance(BANNER_DELAY_MS)
        }
    }

    @Test
    fun `a revoke hides the shown banner and a later enrolment restarts the 30 s`() {
        assertEquals(BannerKind.LAPSED, selector.select(facts(REFUSED, OFF)))
        clock.advance(BANNER_DELAY_MS)
        assertNull(selector.select(facts(NOT_ENROLLED, OFF)))
        assertNull(selector.select(facts(UP, OFF)))
        clock.advance(BANNER_DELAY_MS - 1)
        assertNull(selector.select(facts(UP, OFF)))
        clock.advance(1)
        assertEquals(BannerKind.OFFLINE, selector.select(facts(UP, OFF)))
    }

    @Test
    fun `a revoke inside the 5 s gap hides the shown banner in the same call`() {
        assertEquals(BannerKind.LAPSED, selector.select(facts(REFUSED)))
        clock.advance(BANNER_DEBOUNCE_MS - 1)
        assertNull(selector.select(facts(NOT_ENROLLED)))
        clock.advance(1)
        assertNull(selector.select(facts(NOT_ENROLLED)))
    }

    @Test
    fun `a shown banner is hidden in the same tick as the revoke`() {
        assertEquals(BannerKind.LAPSED, selector.select(facts(REFUSED)))
        assertNull(selector.select(facts(NOT_ENROLLED)))
    }

    @Test
    fun `the revoke hide counts as a change so the next banner after a re-enrolment waits 5 s`() {
        assertEquals(BannerKind.LAPSED, selector.select(facts(REFUSED)))
        clock.advance(100)
        assertNull(selector.select(facts(NOT_ENROLLED)))
        clock.advance(BANNER_DEBOUNCE_MS - 1)
        assertNull(selector.select(facts(REFUSED)))
        clock.advance(1)
        assertEquals(BannerKind.LAPSED, selector.select(facts(REFUSED)))
    }

    @Test
    fun `the named constants are 5 s and 30 s`() {
        assertEquals(5_000L, BANNER_DEBOUNCE_MS)
        assertEquals(30_000L, BANNER_DELAY_MS)
    }
}
