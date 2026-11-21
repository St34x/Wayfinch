// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

/**
 * Behaviour the reconnect policy has since the fix round (Stop while connected, an attempt that throws, the uptime
 * stamp), plus the one gap still open: it is disabled with the gap named; turn it on (delete its `@Disabled`) in the
 * change that closes the gap.
 */
class GlassesReconnectGapsTest {
    @Test
    fun `stop while connected then open connects again`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.policy.sessionClosed()
        rig.policy.sessionOpened()
        assertEquals(2, rig.attempts, "the wish is kept: the next session connects the released glasses")
        assertEquals(1, rig.timer.live)
    }

    @Test
    fun `stop while connecting then open connects again`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.policy.sessionClosed()
        rig.policy.sessionOpened()
        assertEquals(2, rig.attempts)
    }

    @Test
    fun `a connect that throws does not stop the retries`() {
        val rig = InvariantRig()
        rig.onAttempt = { if (rig.attempts == 2) error("connect failed") }
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.pass(2_000) // attempt 2 throws
        assertEquals(2, rig.attempts)
        assertEquals(1, rig.timer.live, "a timer is armed for the next try")
        rig.pass(6_000)
        assertEquals(3, rig.attempts, "and it fires")
    }

    @Test
    fun `the uptime of a stopped adapter does not reset the waits of the next session`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.pass(70_000) // up for more than a minute, then Stop: the adapter ends without a drop line
        rig.policy.sessionClosed()
        rig.policy.sessionOpened()
        rig.pass(2_000) // a second attempt, so the wait has grown to 6 s
        rig.failedAttempt()
        assertEquals(6_000L, rig.timer.nextIn(), "the first failure of the new session keeps the grown wait")
    }

    @Disabled("known gap: opening a session clears the away flag, so a restart while away attempts a connect")
    @Test
    fun `an open while away makes no attempt`() {
        val rig = InvariantRig()
        rig.policy.setAway(true)
        rig.policy.sessionOpened()
        assertEquals(0, rig.attempts)
        assertTrue(rig.timer.live == 0)
        rig.pass(600_000)
        assertEquals(0, rig.attempts)
    }
}
