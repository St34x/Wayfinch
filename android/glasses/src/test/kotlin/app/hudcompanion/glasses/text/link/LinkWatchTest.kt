// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.link

import app.hudcompanion.core.settings.SettingKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.450: the link timer rules on a fake clock: per-step timeouts, keep-alive misses, the timer due time. */
class LinkWatchTest {
    private var now = 1_000L
    private val watch = LinkWatch { now }

    @Test
    fun `the default CONNECTING limit of the app is longer than every connect step together`() {
        val steps = listOf(LinkStep.GATT, LinkStep.MTU, LinkStep.DISCOVERY, LinkStep.AUTH).sumOf { it.limitMs }
        assertEquals(36_000L, steps, "spec K-10: 20 s GATT window, 5 s MTU, 5 s discovery, 6 s auth soft wait")
        val limitMs = SettingKeys.LINK_CONNECTING_LIMIT_S.default * 1_000L
        assertTrue(limitMs > steps, "the limit never cuts a direct connect the step watch still allows")
    }

    @Test
    fun `every connect step has its own limit and a missing step fails the attempt`() {
        watch.connectStarted()
        assertEquals(now + LinkStep.GATT.limitMs, watch.nextDueAt())
        now += LinkStep.GATT.limitMs - 1
        assertEquals(LinkVerdict.Fine, watch.check())
        watch.progressed(LinkStep.MTU)
        now += LinkStep.MTU.limitMs - 1
        assertEquals(LinkVerdict.Fine, watch.check(), "progress restarted the clock")
        now += 1
        assertEquals(LinkVerdict.StepTimedOut(LinkStep.MTU), watch.check())
        assertNull(watch.nextDueAt(), "nothing is due after the attempt failed")
    }

    @Test
    fun `discovery and auth time out too, steps never move back`() {
        watch.connectStarted()
        watch.progressed(LinkStep.AUTH)
        watch.progressed(LinkStep.MTU) // a late line of the other arm
        assertEquals(LinkStep.AUTH, watch.step)
        now += LinkStep.AUTH.limitMs
        assertEquals(LinkVerdict.AuthUnacked, watch.check(), "spec B-09: 6 s soft wait, then the link goes on")
        assertEquals(now, watch.upSince)
        watch.connectStarted()
        watch.progressed(LinkStep.DISCOVERY)
        now += LinkStep.DISCOVERY.limitMs
        assertEquals(LinkVerdict.StepTimedOut(LinkStep.DISCOVERY), watch.check())
    }

    @Test
    fun `auth answered ends the steps`() {
        watch.connectStarted()
        watch.authenticated()
        assertNull(watch.nextDueAt())
        now += 600_000
        assertEquals(LinkVerdict.Fine, watch.check())
        assertEquals(1_000L, watch.upSince)
    }

    @Test
    fun `a background connect waits for the radio link with no time limit, the later steps keep theirs`() {
        watch.connectStarted(background = true)
        assertNull(watch.nextDueAt(), "spec B-34: no time limit on the GATT step")
        now += 24 * 3_600_000L
        assertEquals(LinkVerdict.Fine, watch.check())
        assertEquals(LinkStep.GATT, watch.step)
        watch.progressed(LinkStep.MTU)
        assertEquals(now + LinkStep.MTU.limitMs, watch.nextDueAt())
        now += LinkStep.MTU.limitMs
        assertEquals(LinkVerdict.StepTimedOut(LinkStep.MTU), watch.check())
        watch.connectStarted() // the next direct connect has the GATT limit again
        assertEquals(now + LinkStep.GATT.limitMs, watch.nextDueAt())
    }

    private fun up() {
        watch.connectStarted()
        watch.authenticated()
    }

    @Test
    fun `two missed right echoes in a row mean the link is dead`() {
        up()
        watch.keepAliveSent(left = true)
        assertNull(watch.nextDueAt(), "the left keep-alive arms no echo wait")
        watch.keepAliveSent(left = false)
        assertEquals(now + LinkWatch.ECHO_WAIT_MS, watch.nextDueAt())
        now += LinkWatch.ECHO_WAIT_MS
        assertEquals(LinkVerdict.Fine, watch.check(), "one miss is not a drop")
        now += 55_000
        watch.keepAliveSent(left = false)
        now += LinkWatch.ECHO_WAIT_MS
        assertEquals(LinkVerdict.KeepAliveDead, watch.check())
    }

    @Test
    fun `a right echo clears the misses, a left echo does not`() {
        up()
        watch.keepAliveSent(left = false)
        now += LinkWatch.ECHO_WAIT_MS
        watch.check() // miss 1
        watch.keepAliveSent(left = false)
        watch.echo("L")
        now += LinkWatch.ECHO_WAIT_MS
        assertEquals(LinkVerdict.KeepAliveDead, watch.check(), "a left echo is not the right arm's answer")
        up()
        watch.keepAliveSent(left = false)
        now += LinkWatch.ECHO_WAIT_MS
        watch.check() // miss 1
        watch.keepAliveSent(left = false)
        now += 1_000
        watch.echo("R")
        assertNull(watch.nextDueAt())
        watch.keepAliveSent(left = false)
        now += LinkWatch.ECHO_WAIT_MS
        assertEquals(LinkVerdict.Fine, watch.check(), "the echo reset the count: this is miss 1 again")
        assertEquals(now - LinkWatch.ECHO_WAIT_MS - 0, watch.lastSentAt)
    }

    @Test
    fun `the step lines the driver logs map to steps`() {
        assertEquals(LinkStep.MTU, LinkWatch.stepOf("G2: Connected to LEFT: x"))
        assertEquals(LinkStep.DISCOVERY, LinkWatch.stepOf("G2: onMtuChanged RIGHT mtu=247 status=0"))
        assertEquals(LinkStep.DISCOVERY, LinkWatch.stepOf("G2: requestMtu returned false on LEFT, x"))
        assertEquals(LinkStep.AUTH, LinkWatch.stepOf("G2: Both sides initialized, starting auth sequence"))
        assertNull(LinkWatch.stepOf("G2: Disconnected LEFT"))
    }

    @Test
    fun `every CCCD write has its own 5 s answer deadline and a refused write fails the attempt`() {
        watch.connectStarted()
        watch.progressed(LinkStep.DISCOVERY)
        watch.cccd.written() // the notify characteristic N
        assertEquals(now + LinkStep.CCCD.limitMs, watch.nextDueAt(), "the CCCD write has its own 5 s")
        now += LinkStep.CCCD.limitMs - 1
        watch.cccd.done(ok = true)
        watch.progressed(LinkStep.AUTH)
        watch.cccd.written() // the audio characteristic A: a fresh 5 s
        now += LinkStep.CCCD.limitMs - 1
        assertEquals(LinkVerdict.Fine, watch.check())
        now += 1
        assertEquals(LinkVerdict.StepTimedOut(LinkStep.CCCD), watch.check(), "an unanswered CCCD write fails")
        assertNull(watch.nextDueAt())
        watch.connectStarted()
        watch.progressed(LinkStep.DISCOVERY)
        watch.cccd.written()
        watch.cccd.done(ok = false)
        watch.cccd.written() // the next queued write does not hide the refusal
        assertEquals(LinkVerdict.StepTimedOut(LinkStep.CCCD), watch.check(), "a refused CCCD write fails at once")
        watch.cccd.written()
        assertNull(watch.nextDueAt(), "no CCCD deadline while no link is being set up")
    }

    @Test
    fun `the CCCD answer lines map to written or refused`() {
        assertEquals(true, LinkWatch.cccdAnswerOf("G2: cccd-done LEFT 00002760-x status=0"))
        assertEquals(false, LinkWatch.cccdAnswerOf("G2: cccd-done RIGHT 00002760-x status=133"))
        assertNull(LinkWatch.cccdAnswerOf("G2: cccd-write next"))
        assertEquals(5_000L, LinkStep.MTU.limitMs)
        assertEquals(5_000L, LinkStep.DISCOVERY.limitMs)
        assertEquals(5_000L, LinkStep.CCCD.limitMs)
    }
}
