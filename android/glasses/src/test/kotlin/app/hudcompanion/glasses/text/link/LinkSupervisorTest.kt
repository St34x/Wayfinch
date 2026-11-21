// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import app.hudcompanion.glasses.gate.FrameGuard
import app.hudcompanion.glasses.text.DriverLinkActions
import app.hudcompanion.glasses.text.log.MaskingLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.450: the supervisor's one timer, its drop records and verdicts; the vendor settings frames stay denied. */
class LinkSupervisorTest {
    private var now = 0L
    private val pending = mutableListOf<Pair<Long, () -> Unit>>()
    private var cancels = 0
    private val drops = mutableListOf<LinkDrop>()
    private val verdicts = mutableListOf<LinkVerdict>()
    private val timer =
        LinkTimer { delayMs, run ->
            val entry = (now + delayMs) to run
            pending += entry
            val cancel: () -> Unit = {
                cancels++
                pending.remove(entry)
            }
            cancel
        }
    private val link = LinkSupervisor({ now }, timer, { drops += it }) { verdicts += it }
    private val notes = mutableListOf<String>() // the event lines of the glasses log (the adapter's log note)

    init {
        // the adapter's own note path (masked log), so the lines are the ones the glasses log gets
        link.upkeep.actions =
            DriverLinkActions({ error("no driver in a JVM test") }, { it.run() }, { false }, MaskingLog { notes += it })
    }

    private fun runDue() {
        val due = pending.filter { it.first <= now }
        pending.removeAll(due)
        due.forEach { it.second() }
    }

    @Test
    fun `at most one timer is pending and a stuck step fails with a drop record by us`() {
        link.connectStarted()
        link.line("G2: Connected to LEFT: x")
        link.line("G2: onMtuChanged LEFT mtu=247 status=0")
        assertEquals(1, pending.size)
        now += LinkStep.DISCOVERY.limitMs
        runDue()
        assertEquals(listOf<LinkVerdict>(LinkVerdict.StepTimedOut(LinkStep.DISCOVERY)), verdicts)
        val drop = drops.single()
        assertEquals("BOTH", drop.arm)
        assertEquals(LinkDrop.US, drop.closedBy)
        assertEquals("timeout-discovery", drop.reason)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun `an auth timeout shows no hint and a refusal shows the close-the-Even-app hint at once`() {
        link.connectStarted()
        link.line("G2: Both sides initialized, starting auth sequence")
        now += LinkStep.AUTH.limitMs
        runDue()
        assertEquals(null, link.hint.value, "an unanswered auth sets no hint (only a refusal does)")
        assertEquals(listOf<LinkVerdict>(LinkVerdict.AuthUnacked), verdicts)
        assertTrue(drops.isEmpty(), "an unanswered auth is not a drop")
        link.connectStarted()
        link.authenticated()
        assertEquals(null, link.hint.value, "a good auth clears the hint")
        link.authRefused()
        assertEquals(LinkHint.CLOSE_VENDOR_APP, link.hint.value)
    }

    @Test
    fun `an arm drop records arm, status, who closed, uptime and keep-alive stamps`() {
        link.connectStarted()
        link.line("G2: onMtuChanged LEFT mtu=512 status=0")
        link.line("G2: onMtuChanged RIGHT mtu=247 status=0")
        link.authenticated()
        link.priority = "balanced"
        link.battery = 77
        now = 60_000
        link.keepAliveSent(left = false)
        now = 61_000
        link.echo("R")
        now = 90_000
        link.armDropped("LEFT", 8)
        val drop = drops.single()
        val expected =
            LinkDrop(
                arm = "LEFT",
                gattStatus = 8,
                closedBy = LinkDrop.OS,
                reason = "arm-drop",
                livedMs = 90_000,
                lastSentAgoMs = 30_000,
                lastEchoAgoMs = 29_000,
                glassesBattery = 77,
                stateBefore = "ready",
                endedBy = "radio",
                mtuLeft = 512,
                mtuRight = 247,
                priority = "balanced",
            )
        assertEquals(expected, drop.copy(arms = null))
        assertEquals(0, drop.arms?.writeFail, "spec B-18: the per-arm facts ride on every record")
        assertEquals(LinkDrop.REMOTE, LinkDrop.closedByOf(19))
        assertTrue(pending.isEmpty(), "a drop leaves nothing due")
        link.connectStarted()
        link.authenticated()
        link.armDropped("RIGHT", 19)
        assertEquals("firmware", drops.last().endedBy, "status 19: the glasses ended the link")
        assertEquals("high", drops.last().priority, "every connect asks HIGH first")
    }

    @Test
    fun `an unanswered CCCD write fails the attempt with a record of the step and the state before`() {
        link.connectStarted()
        link.line("G2: Connected to LEFT: x")
        link.line("G2: onMtuChanged LEFT mtu=512 status=0")
        link.line("G2: cccd-write next")
        now += LinkStep.CCCD.limitMs
        runDue()
        assertEquals(listOf<LinkVerdict>(LinkVerdict.StepTimedOut(LinkStep.CCCD)), verdicts)
        val drop = drops.single()
        assertEquals("timeout-cccd", drop.reason)
        assertEquals("connecting_discovery", drop.stateBefore)
        assertEquals("step_timeout", drop.endedBy)
        assertEquals(512, drop.mtuLeft)
    }

    @Test
    fun `two missed echoes give one dead-link verdict and a record`() {
        link.connectStarted()
        link.authenticated()
        repeat(2) {
            link.keepAliveSent(left = false)
            now += LinkWatch.ECHO_WAIT_MS
            runDue()
            now += 55_000
        }
        assertEquals(listOf<LinkVerdict>(LinkVerdict.KeepAliveDead), verdicts)
        assertEquals("keepalive-missed", drops.single().reason)
        assertEquals("keepalive_miss", drops.single().endedBy)
        assertEquals("ready", drops.single().stateBefore)
    }

    @Test
    fun `a connect start clears the close-the-Even-app hint of an earlier link and keeps pair-first`() {
        link.connectStarted()
        link.line("G2: Both sides initialized, starting auth sequence")
        now += LinkStep.AUTH.limitMs
        runDue()
        assertEquals(null, link.hint.value, "an unanswered auth sets no hint")
        assertTrue(link.isUp, "the soft wait made the link ready")
        link.authRefused()
        assertEquals(LinkHint.CLOSE_VENDOR_APP, link.hint.value)
        link.armDropped("RIGHT", 8)
        assertFalse(link.isUp)
        assertEquals(LinkHint.CLOSE_VENDOR_APP, link.hint.value, "a drop keeps it until the next attempt")
        link.connectStarted()
        assertEquals(null, link.hint.value, "the next attempt finds out again")
        link.notBonded()
        link.connectStarted()
        assertEquals(LinkHint.PAIR_FIRST, link.hint.value, "pair-first is not the Even app's hint")
    }

    @Test
    fun `no vendor settings frame passes the gate`() {
        val guard = FrameGuard()
        val wakeWordOff = byteArrayOf(0x08, 0x01, 0x10, 0x00) // any 0x07 frame
        val dashboardInit = byteArrayOf(0x08, 0x01, 0x10, 0x00) // 0x0C {1:1, 2:0}
        assertFalse(guard.decide(0x07, wakeWordOff).allowed, "Hey Even settings")
        assertFalse(guard.decide(0x0C, dashboardInit).allowed, "the 0x0C init frame")
        assertFalse(guard.decide(0x01, byteArrayOf(0x08, 0x02)).allowed, "dashboard settings")
        assertTrue(guard.decide(0x80, byteArrayOf(0x08, 0x0E)).allowed, "the keep-alive 0x80:14 is allowed")
    }

    @Test
    fun `a keep-alive and its echo give one keepalive event each, the echo with its latency and RSSI`() {
        link.authenticated()
        notes.clear()
        link.keepAliveSent(true)
        link.upkeep.stamps.rssi("LEFT", -61)
        now += 45
        link.echo("L")
        link.echo("R") // no keep-alive went to the right arm: no latency, no RSSI yet
        assertEquals(
            listOf(
                "ev=keepalive dir=tx arm=L",
                "ev=keepalive dir=rx arm=L latency_ms=45 rssi=-61",
                "ev=keepalive dir=rx arm=R latency_ms=- rssi=-",
            ),
            notes,
        )
    }

    @Test
    fun `an arm drop gives one arm_drop event with the arm and the GATT status`() {
        link.authenticated()
        notes.clear()
        link.armDropped("RIGHT", 8)
        assertEquals(listOf("ev=arm_drop arm=RIGHT gatt_status=8"), notes)
    }

    @Test
    fun `both arms answering auth give one ready event`() {
        link.connectStarted()
        assertEquals(emptyList<String>(), notes, "a connect start is no ready")
        link.authenticated()
        assertEquals(listOf("ev=ready"), notes)
    }

    @Test
    fun `an unanswered auth gives its vendor_app_conflict event and a refusal gives one while the hint shows`() {
        link.connectStarted()
        link.line("G2: Both sides initialized, starting auth sequence")
        now += LinkStep.AUTH.limitMs
        runDue()
        assertEquals(listOf("ev=vendor_app_conflict cause=auth_unacked"), notes)
        link.authRefused() // the unanswered auth set no hint: the refusal shows it, with its event
        link.authRefused() // the hint already shows: no second event
        assertEquals(
            listOf("ev=vendor_app_conflict cause=auth_unacked", "ev=vendor_app_conflict cause=auth_refused"),
            notes,
        )
        link.connectStarted() // the hint goes at a connect start
        link.authRefused()
        assertEquals(
            listOf(
                "ev=vendor_app_conflict cause=auth_unacked",
                "ev=vendor_app_conflict cause=auth_refused",
                "ev=vendor_app_conflict cause=auth_refused",
            ),
            notes,
        )
    }

    @Test
    fun `a refused auth shows the hint with its event line, an unanswered auth after it leaves the hint as it was`() {
        link.connectStarted()
        link.authRefused()
        assertEquals(LinkHint.CLOSE_VENDOR_APP, link.hint.value)
        assertEquals(listOf("ev=vendor_app_conflict cause=auth_refused"), notes)
        link.line("G2: Both sides initialized, starting auth sequence")
        now += LinkStep.AUTH.limitMs
        runDue()
        assertEquals(LinkHint.CLOSE_VENDOR_APP, link.hint.value)
    }

    @Test
    fun `the pair-first hint is unchanged and a timed-out step sets no Even-app hint`() {
        link.notBonded()
        assertEquals(LinkHint.PAIR_FIRST, link.hint.value)
        link.connectStarted()
        link.line("G2: Connected to LEFT: x")
        link.line("G2: onMtuChanged LEFT mtu=247 status=0")
        now += LinkStep.DISCOVERY.limitMs
        runDue()
        assertEquals(listOf<LinkVerdict>(LinkVerdict.StepTimedOut(LinkStep.DISCOVERY)), verdicts)
        assertEquals(LinkHint.PAIR_FIRST, link.hint.value, "pair-first stays; a timeout adds no Even-app hint")
    }
}
