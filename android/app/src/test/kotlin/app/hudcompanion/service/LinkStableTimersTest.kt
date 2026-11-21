// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The operator's APK 5336 log: keep-alives 5-43 min apart for a 60 s timer while the phone slept (uptime timers), and
 * a link that flapped every ~10 s for 10 min before the app waited for the glasses. Base F2 #12, K-08, K-09.
 */
class LinkStableTimersTest {
    /** One armed timer per call, fired by the test; [cancels] counts the cancels it got. */
    private class Hand : ReconnectTimer {
        val runs = mutableListOf<() -> Unit>()
        var cancels = 0

        override fun after(
            delayMs: Long,
            run: () -> Unit,
        ): () -> Unit {
            runs += run
            return { cancels++ }
        }
    }

    private val thread = Hand()
    private val alarm = Hand()

    @Test
    fun `the keep-alive runs once at the first of its uptime timer and its wake-up alarm, the other is cancelled`() {
        var ran = 0
        FirstOfTimers(thread, alarm) { true }.after(60_000) { ran++ }
        assertEquals(1, alarm.runs.size, "the alarm is armed beside the uptime timer")
        alarm.runs.single()() // the phone slept: the alarm comes first
        assertEquals(1, ran)
        assertEquals(1, thread.cancels, "the uptime timer is cancelled")
        thread.runs.single()() // a late uptime tick changes nothing
        assertEquals(1, ran)
    }

    @Test
    fun `awake, the uptime timer runs it and the alarm is cancelled, and a cancel ends both`() {
        var ran = 0
        val timers = FirstOfTimers(thread, alarm) { true }
        timers.after(60_000) { ran++ }
        thread.runs.single()()
        assertEquals(1, ran)
        assertEquals(1, alarm.cancels)
        val cancel = timers.after(60_000) { ran++ }
        cancel()
        thread.runs.last()()
        alarm.runs.last()()
        assertEquals(1, ran, "a cancelled timer never runs")
    }

    @Test
    fun `with the setting off only the uptime timer is armed, and a setting read that throws counts as on`() {
        FirstOfTimers(thread, alarm) { false }.after(60_000) {}
        assertTrue(alarm.runs.isEmpty(), "no alarm, no wake lock")
        assertEquals(1, thread.runs.size)
        FirstOfTimers(thread, alarm) { error("store unreadable") }.after(60_000) {}
        assertEquals(1, alarm.runs.size)
    }

    @Test
    fun `the ladder keeps the spec's 2, 6, 10 s by default and its last step is the setting`() {
        var max = 10_000L
        val backoff = GlassesBackoff({ 0L }, maxMs = { max })
        val steps = (1..4).map { backoff.delayMs().also { backoff.fired() } }
        assertEquals(listOf(2_000L, 6_000L, 10_000L, 10_000L), steps)
        max = 30_000L
        assertEquals(30_000L, backoff.delayMs(), "a longer last step")
        backoff.reset()
        max = 4_000L
        val short = (1..3).map { backoff.delayMs().also { backoff.fired() } }
        assertEquals(listOf(2_000L, 4_000L, 4_000L), short, "no step is longer than the setting")
    }

    @Test
    fun `waiting for the glasses starts after the set time, never with none`() {
        var now = 0L
        var after: Long? = 60_000L
        val backoff = GlassesBackoff({ now }, waitingAfterMs = { after })
        backoff.down()
        now = 59_999L
        assertFalse(backoff.waiting())
        now = 60_000L
        assertTrue(backoff.waiting())
        after = null
        now = 10 * 3_600_000L
        assertFalse(backoff.waiting(), "0 s in the setting: the ladder goes on")
        assertEquals(null, backoff.waitingAt())
    }

    @Test
    fun `the policy reads the ladder and waiting settings`() {
        val rig = ReconnectRig(wished = true)
        rig.policy.retryMaxMs = { 20_000L }
        rig.policy.waitingAfterMs = { 30_000L }
        rig.policy.sessionOpened()
        listOf(2, 6, 20).forEach { seconds ->
            rig.failedAttempt()
            rig.nextAttemptIn(seconds * 1_000L)
        }
        rig.failedAttempt()
        rig.timer.advance(2_000L) // 30 s since the first failed attempt
        assertTrue(rig.policy.waitingForGlasses, "30 s without a link")
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        assertFalse(rig.policy.waitingForGlasses)
    }
}
