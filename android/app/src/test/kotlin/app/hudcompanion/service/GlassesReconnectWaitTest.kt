// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Spec B-22 / B-31: the policy says the wait of its armed retry timer, for "Reconnecting in N s"; each armed timer and
 * each stretch of waiting for the glasses is an event line of the glasses log.
 */
class GlassesReconnectWaitTest {
    private val rig = ReconnectRig(wished = true)

    @Test
    fun `the armed wait follows the ladder and is gone while an attempt runs or the link is up`() {
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        assertNull(rig.policy.nextDelayMs.value, "no wait while the attempt is in flight")
        rig.state(GlassesTextState.CONNECTED)
        assertNull(rig.policy.nextDelayMs.value, "no wait while up")
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(2_000L, rig.policy.nextDelayMs.value, "the first wait after a drop")
        rig.nextAttemptIn(2_000)
        assertEquals(6_000L, rig.policy.nextDelayMs.value, "the next timer is armed with the attempt")
        rig.state(GlassesTextState.CONNECTING)
        assertNull(rig.policy.nextDelayMs.value)
        rig.state(GlassesTextState.ERROR)
        assertEquals(6_000L, rig.policy.nextDelayMs.value)
    }

    @Test
    fun `giving up, a stop and being away leave no wait`() {
        rig.policy.sessionOpened()
        rig.failedAttempt()
        assertEquals(2_000L, rig.policy.nextDelayMs.value)
        rig.policy.setAway(true)
        assertNull(rig.policy.nextDelayMs.value, "away: nothing armed")
        rig.policy.setAway(false)
        rig.failedAttempt()
        assertEquals(2_000L, rig.policy.nextDelayMs.value, "back in range: the ladder starts again")
        rig.policy.sessionClosed()
        assertNull(rig.policy.nextDelayMs.value, "stop")
        rig.policy.connectRequested()
        rig.policy.giveUp()
        assertNull(rig.policy.nextDelayMs.value, "give up")
        assertEquals(0, rig.timer.armed, "planted check: the wait never outlives its timer")
    }

    @Test
    fun `every armed retry timer gives one retry_scheduled event with attempt, delay and reason`() {
        rig.policy.sessionOpened()
        assertEquals("ev=retry_scheduled attempt=0 delay_ms=2000 reason=attempt", GlassesLines.recent().last())
        rig.state(GlassesTextState.CONNECTING) // the timer is cancelled: no event
        rig.state(GlassesTextState.ERROR)
        assertEquals("ev=retry_scheduled attempt=0 delay_ms=2000 reason=error", GlassesLines.recent().last())
        rig.timer.advance(2_000)
        assertEquals("ev=retry_scheduled attempt=1 delay_ms=6000 reason=attempt", GlassesLines.recent().last())
    }

    @Test
    fun `waiting for the glasses gives one waiting_start, and waiting_end with its length when an arm connects`() {
        rig.policy.sessionOpened()
        while (!rig.policy.waitingForGlasses) {
            rig.failedAttempt()
            rig.timer.advance(checkNotNull(rig.policy.nextDelayMs.value))
        }
        val start = GlassesLines.recent().takeLast(2)
        assertTrue(start.first().startsWith("ev=waiting_start attempt="), start.toString())
        rig.state(GlassesTextState.CONNECTING) // the background connect is in flight
        rig.timer.advance(300_000)
        rig.state(GlassesTextState.CONNECTED)
        assertEquals("ev=waiting_end duration_ms=300000 cause=connected", GlassesLines.recent().last())
        rig.state(GlassesTextState.DISCONNECTED)
        rig.state(GlassesTextState.CONNECTED)
        assertFalse(GlassesLines.recent().last().startsWith("ev=waiting_end"), "no stretch, no second waiting_end")
    }
}
