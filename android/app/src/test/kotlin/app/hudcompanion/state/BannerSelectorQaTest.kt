// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.state.BannerSelectorQaTest.On.LONG
import app.hudcompanion.state.BannerSelectorQaTest.On.NOTIF
import app.hudcompanion.state.BannerSelectorQaTest.On.OFF
import app.hudcompanion.state.LinkRowState.CONNECTING
import app.hudcompanion.state.LinkRowState.ELSEWHERE
import app.hudcompanion.state.LinkRowState.FAULT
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
import kotlin.random.Random

private val QA_ROWS = LinkRowState.entries
private val QA_STEPS = longArrayOf(0, 1, 100, 999, 1_000, 4_999, 5_000, 5_001, 12_000, 29_999, 30_000, 31_000)

/** Priority of a kind written out from the table of `10-phone-screens.md` 7.1 (smaller = higher). */
private fun qaPrio(kind: BannerKind): Int =
    when (kind) {
        BannerKind.LAPSED -> 2
        BannerKind.UPDATE -> 3
        BannerKind.STOPPED -> 4
        BannerKind.NOT_RUNNING -> 5
        BannerKind.LONG_OUTAGE -> 6
        BannerKind.OFFLINE -> 7
        BannerKind.NOTIFICATIONS_HIDDEN -> 8
    }

/**
 * A second, rule-by-rule model of the table, rebuilt from the spec text (rule L7: text changes at most once per 5 s).
 * [check] is called after every `select` and asserts what must hold: any change of the output (a banner, another
 * banner, or none) comes at least 5 s after the previous change, except the hide on a revoke, which comes at once, and
 * goes to the due state of that moment (the highest kind whose condition holds, none when revoked); a revoked row
 * always shows none, and once 5 s passed without a change the output is that due state.
 */
private class QaOracle {
    private var offSince: Long? = null
    private var last: BannerKind? = null
    private var changedAt: Long? = null
    private var now = 0L

    fun check(
        facts: BannerFacts,
        out: BannerKind?,
        at: Long,
        tag: String,
    ) {
        now = at
        val revoked = facts.row == NOT_ENROLLED
        offSince = track(offSince, facts.serverOff && !revoked)
        val due = if (revoked) null else eligible(facts).minByOrNull { qaPrio(it) }
        val since = changedAt
        val gapOver = since == null || now - since >= 5_000
        if (revoked) assertNull(out, "a revoked row shows no banner: $tag")
        if (out != last) {
            assertTrue(gapOver || revoked, "a second text change inside 5 s: $tag")
            assertEquals(due, out, "a change must go to the due state: $tag")
            changedAt = now
        } else if (gapOver) {
            assertEquals(due, out, "the settled slot differs from the due state: $tag")
        }
        last = out
    }

    private fun track(
        start: Long?,
        holds: Boolean,
    ): Long? = if (holds) start ?: now else null

    private fun delayed(start: Long?): Boolean = start != null && now - start >= 30_000

    private fun eligible(facts: BannerFacts): Set<BannerKind> {
        val rowKind =
            when (facts.row) {
                REFUSED -> BannerKind.LAPSED
                UPDATE -> BannerKind.UPDATE
                STOPPED -> BannerKind.STOPPED
                NOT_RUNNING -> BannerKind.NOT_RUNNING
                else -> null
            }
        return setOfNotNull(
            rowKind,
            BannerKind.LONG_OUTAGE.takeIf { facts.longOutage },
            BannerKind.OFFLINE.takeIf { delayed(offSince) },
            BannerKind.NOTIFICATIONS_HIDDEN.takeIf { facts.notificationsHidden },
        )
    }
}

/**
 * Independent edge tests for [BannerSelector] (T1.381c QA, adapted to the 5 s rule between any two text changes).
 * Oracles come from the task acceptance text and `10-phone-screens.md` 7.1 / rule L7 / UX-PHONE-12 (5 s and 30 s as
 * literals, priority order written out), not from the code.
 */
class BannerSelectorQaTest {
    /** The raw conditions besides the row state. */
    enum class On { LONG, OFF, NOTIF }

    private var now = 0L
    private val sel = BannerSelector { now }

    private fun f(
        row: LinkRowState = UP,
        vararg on: On,
    ) = BannerFacts(row, LONG in on, OFF in on, NOTIF in on)

    private fun at(
        t: Long,
        facts: BannerFacts,
    ): BannerKind? {
        now = t
        return sel.select(facts)
    }

    @Test
    fun `stepping down the priority ladder takes one change per 5 s and the 30 s run from the condition start`() {
        val all = f(UP, LONG, OFF, NOTIF)
        assertEquals(BannerKind.LONG_OUTAGE, at(0, all))
        assertEquals(BannerKind.LONG_OUTAGE, at(30_000, all))
        assertEquals(BannerKind.OFFLINE, at(40_000, f(UP, OFF, NOTIF)))
        val noOff = f(UP, NOTIF)
        assertEquals(BannerKind.OFFLINE, at(41_000, noOff))
        assertEquals(BannerKind.OFFLINE, at(44_999, noOff))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(45_000, noOff))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(49_999, f()))
        assertNull(at(50_000, f()))
        assertNull(at(200_000, f()))
    }

    @Test
    fun `row banners change at most every 5 s upward and downward`() {
        assertEquals(BannerKind.NOT_RUNNING, at(0, f(NOT_RUNNING)))
        assertEquals(BannerKind.NOT_RUNNING, at(1, f(STOPPED)))
        assertEquals(BannerKind.NOT_RUNNING, at(2, f(UPDATE)))
        assertEquals(BannerKind.NOT_RUNNING, at(4_999, f(REFUSED)))
        assertEquals(BannerKind.LAPSED, at(5_000, f(REFUSED)))
        assertEquals(BannerKind.LAPSED, at(5_010, f(UPDATE)))
        assertEquals(BannerKind.LAPSED, at(9_999, f(UPDATE)))
        assertEquals(BannerKind.UPDATE, at(10_000, f(UPDATE)))
        assertEquals(BannerKind.UPDATE, at(14_999, f(STOPPED)))
        assertEquals(BannerKind.STOPPED, at(15_000, f(STOPPED)))
        assertEquals(BannerKind.STOPPED, at(19_999, f(NOT_RUNNING)))
        assertEquals(BannerKind.NOT_RUNNING, at(20_000, f(NOT_RUNNING)))
    }

    @Test
    fun `rows that are no banner show nothing however long they last`() {
        for (row in listOf(UP, CONNECTING, ELSEWHERE, FAULT)) {
            assertNull(at(0, f(row)), "row $row")
            assertNull(at(100_000, f(row)), "row $row")
        }
    }

    @Test
    fun `kinds without a delay show on the very first call`() {
        val cases =
            listOf(
                f(REFUSED) to BannerKind.LAPSED,
                f(UPDATE) to BannerKind.UPDATE,
                f(STOPPED) to BannerKind.STOPPED,
                f(NOT_RUNNING) to BannerKind.NOT_RUNNING,
                f(UP, LONG) to BannerKind.LONG_OUTAGE,
                f(UP, NOTIF) to BannerKind.NOTIFICATIONS_HIDDEN,
            )
        for ((facts, kind) in cases) {
            assertEquals(kind, BannerSelector { 42L }.select(facts), "facts $facts")
        }
    }

    @Test
    fun `the offline delay is exactly 30 s and needs no tick in between`() {
        assertNull(at(0, f(UP, OFF)))
        assertNull(at(29_999, f(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, at(30_000, f(UP, OFF)))
        val sparse = BannerSelector { now }
        now = 1_000
        assertNull(sparse.select(f(UP, OFF)))
        now = 31_000
        assertEquals(BannerKind.OFFLINE, sparse.select(f(UP, OFF)))
    }

    @Test
    fun `a one tick break of offline restarts the full 30 s`() {
        assertNull(at(0, f(UP, OFF)))
        assertNull(at(29_999, f()))
        assertNull(at(30_000, f(UP, OFF)))
        assertNull(at(59_999, f(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, at(60_000, f(UP, OFF)))
    }

    @Test
    fun `a row change between non-banner rows does not restart the offline count`() {
        at(0, f(CONNECTING, OFF))
        at(15_000, f(ELSEWHERE, OFF))
        assertEquals(BannerKind.OFFLINE, at(30_000, f(FAULT, OFF)))
    }

    @Test
    fun `the offline count runs under a higher banner and the banner swaps once the 5 s are over`() {
        assertNull(at(0, f(UP, OFF)))
        assertEquals(BannerKind.LAPSED, at(28_000, f(REFUSED, OFF)))
        assertEquals(BannerKind.LAPSED, at(31_000, f(UP, OFF)))
        assertEquals(BannerKind.LAPSED, at(32_999, f(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, at(33_000, f(UP, OFF)))
    }

    @Test
    fun `a higher banner cleared before the delay ended leaves offline waiting for the delay`() {
        assertEquals(BannerKind.LAPSED, at(0, f(REFUSED, OFF)))
        assertNull(at(10_000, f(UP, OFF)))
        assertNull(at(15_000, f(UP, OFF)))
        assertNull(at(29_999, f(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, at(30_000, f(UP, OFF)))
    }

    @Test
    fun `the 5 s are counted from the last change and polling does not extend them`() {
        assertEquals(BannerKind.LAPSED, at(0, f(REFUSED, NOTIF)))
        var t = 500L
        while (t < 5_000L) {
            assertEquals(BannerKind.LAPSED, at(t, f(UP, NOTIF)), "t=$t")
            t += 500
        }
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(5_000, f(UP, NOTIF)))
    }

    @Test
    fun `facts changing during the gap neither end nor extend it`() {
        assertEquals(BannerKind.UPDATE, at(0, f(UPDATE, NOTIF)))
        assertEquals(BannerKind.UPDATE, at(100, f(UP, NOTIF)))
        assertEquals(BannerKind.UPDATE, at(1_000, f(STOPPED)))
        assertEquals(BannerKind.UPDATE, at(2_000, f(NOT_RUNNING, NOTIF)))
        assertEquals(BannerKind.UPDATE, at(3_000, f()))
        assertEquals(BannerKind.UPDATE, at(4_999, f(STOPPED, NOTIF)))
        assertEquals(BannerKind.STOPPED, at(5_000, f(STOPPED, NOTIF)))
    }

    @Test
    fun `a higher banner waits for the gap like a lower one`() {
        assertEquals(BannerKind.UPDATE, at(0, f(UPDATE)))
        assertEquals(BannerKind.UPDATE, at(100, f(STOPPED)))
        assertEquals(BannerKind.UPDATE, at(200, f(REFUSED)))
        assertEquals(BannerKind.UPDATE, at(4_999, f(REFUSED)))
        assertEquals(BannerKind.LAPSED, at(5_000, f(REFUSED)))
    }

    @Test
    fun `a banner that comes and goes inside the gap is never shown`() {
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(0, f(UP, NOTIF)))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(100, f(UPDATE, NOTIF)))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(300, f(UP, NOTIF)))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(5_300, f(UP, NOTIF)))
    }

    @Test
    fun `a change after the gap is made on the very call that sees it`() {
        assertEquals(BannerKind.LAPSED, at(0, f(REFUSED)))
        assertEquals(BannerKind.LAPSED, at(0, f()))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(10_000, f(UP, NOTIF)))
    }

    @Test
    fun `a banner due late in the gap shows when the gap ends`() {
        assertEquals(BannerKind.LAPSED, at(0, f(REFUSED)))
        assertEquals(BannerKind.LAPSED, at(100, f()))
        assertEquals(BannerKind.LAPSED, at(4_999, f(UP, NOTIF)))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, at(5_000, f(UP, NOTIF)))
    }

    @Test
    fun `a revoke hides every kind in the same call and keeps all of them hidden`() {
        val shown = listOf(f(REFUSED), f(UPDATE), f(STOPPED), f(NOT_RUNNING), f(UP, LONG), f(UP, NOTIF))
        for (facts in shown) {
            val s = BannerSelector { now }
            now = 0
            val kind = s.select(facts)
            assertTrue(kind != null, "facts $facts")
            now = 4_999
            assertNull(s.select(facts.copy(row = NOT_ENROLLED)), "revoked inside the gap over $facts")
            now = 5_000
            assertNull(s.select(facts.copy(row = NOT_ENROLLED)), "revoked after the gap over $facts")
            now = 1_000_000
            assertNull(s.select(facts.copy(row = NOT_ENROLLED)), "revoked later over $facts")
        }
    }

    @Test
    fun `revoked is no banner on the first call and right at the 30 s boundary`() {
        val revoked = f(NOT_ENROLLED, LONG, OFF, NOTIF)
        assertNull(at(0, revoked))
        assertNull(at(30_000, revoked))
        val s2 = BannerSelector { now }
        now = 0
        s2.select(f(UP, OFF))
        now = 30_000
        assertNull(s2.select(f(NOT_ENROLLED, OFF)))
    }

    @Test
    fun `a revoke inside the gap hides the banner and a later enrolment starts the delays from zero`() {
        assertEquals(BannerKind.LAPSED, at(0, f(REFUSED, OFF)))
        assertEquals(BannerKind.LAPSED, at(10, f(UP, OFF)))
        assertNull(at(20, f(NOT_ENROLLED, OFF)))
        assertNull(at(40_000, f(UP, OFF)))
        assertNull(at(69_999, f(UP, OFF)))
        assertEquals(BannerKind.OFFLINE, at(70_000, f(UP, OFF)))
    }

    @Test
    fun `calling twice at the same instant gives the same answer`() {
        val steps =
            listOf(
                0L to f(REFUSED, NOTIF),
                100L to f(UP, NOTIF),
                100L to f(UP, NOTIF),
                5_100L to f(UP, NOTIF),
                5_100L to f(UP, NOTIF),
            )
        for ((t, facts) in steps) {
            val first = at(t, facts)
            assertEquals(first, at(t, facts), "t=$t")
        }
    }

    @Test
    fun `the boundaries hold on negative and very large clock bases`() {
        for (base in listOf(-9_000_000_000L, -1L, 0L, 4_000_000_000_000L)) {
            val s = BannerSelector { now }
            val facts = f(UP, NOTIF, OFF)
            now = base
            assertEquals(BannerKind.LAPSED, s.select(f(REFUSED, NOTIF, OFF)), "base $base")
            now = base + 1
            assertEquals(BannerKind.LAPSED, s.select(facts), "base $base")
            now = base + 4_999
            assertEquals(BannerKind.LAPSED, s.select(facts), "base $base")
            now = base + 5_000
            assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, s.select(facts), "base $base")
            now = base + 29_999
            assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, s.select(facts), "base $base")
            now = base + 30_000
            assertEquals(BannerKind.OFFLINE, s.select(facts), "base $base")
        }
    }

    @Test
    fun `random fact and time sequences keep the priority gap delay and revoke invariants`() {
        for (seed in 1..8) runRandomSequence(seed)
    }

    private fun randomFacts(rnd: Random) =
        BannerFacts(
            row = if (rnd.nextInt(4) == 0) NOT_ENROLLED else QA_ROWS[rnd.nextInt(QA_ROWS.size)],
            longOutage = rnd.nextBoolean(),
            serverOff = rnd.nextInt(3) != 0,
            notificationsHidden = rnd.nextBoolean(),
        )

    private fun runRandomSequence(seed: Int) {
        val rnd = Random(seed)
        val s = BannerSelector { now }
        val oracle = QaOracle()
        now = rnd.nextLong(-5_000_000, 5_000_000)
        var facts = f()
        repeat(6_000) { i ->
            if (rnd.nextInt(3) == 0) facts = randomFacts(rnd)
            now += QA_STEPS[rnd.nextInt(QA_STEPS.size)]
            val out = s.select(facts)
            oracle.check(facts, out, now, "seed=$seed i=$i t=$now facts=$facts out=$out")
        }
    }
}
