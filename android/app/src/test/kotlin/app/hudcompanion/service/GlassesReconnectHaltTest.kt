// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Spec B-32: not bonded / permission missing / Bluetooth off = halt, no retry timer; Bluetooth `STATE_ON` = one attempt
 * at once; the user's Connect and a session open still try.
 */
class GlassesReconnectHaltTest {
    private val rig = ReconnectRig(wished = true)
    private var halt = false

    init {
        rig.policy.halted = { halt }
    }

    @Test
    fun `a halt arms no retry, however long it lasts`() {
        rig.policy.sessionOpened()
        assertEquals(1, rig.attempts)
        halt = true
        rig.failedAttempt()
        assertNull(rig.policy.nextDelayMs.value, "halt: no wait shown")
        assertEquals(0, rig.timer.armed, "halt: no timer")
        rig.timer.advance(60 * 60_000L)
        assertEquals(1, rig.attempts, "no retry in an hour of halt")
    }

    @Test
    fun `Bluetooth off found at the attempt (ERROR at once) cancels the retry already armed`() {
        rig.policy.sessionOpened()
        assertEquals(1, rig.timer.armed, "the next retry is armed with the attempt")
        halt = true
        rig.state(GlassesTextState.ERROR)
        assertEquals(0, rig.timer.armed, "halt: the armed retry is gone")
        assertNull(rig.policy.nextDelayMs.value)
    }

    @Test
    fun `Bluetooth on ends the halt with one attempt at once and the ladder from 2 s`() {
        rig.policy.sessionOpened()
        halt = true
        rig.failedAttempt()
        halt = false
        rig.policy.bluetoothOn()
        assertEquals(2, rig.attempts, "one attempt at STATE_ON, no wait")
        rig.failedAttempt()
        assertEquals(2_000L, rig.policy.nextDelayMs.value, "the ladder starts again")
    }

    @Test
    fun `Bluetooth on does nothing when the glasses are not wanted or the session is closed`() {
        rig.policy.bluetoothOn()
        assertEquals(0, rig.attempts, "no session yet")
        rig.policy.sessionOpened()
        rig.policy.sessionClosed()
        rig.policy.bluetoothOn()
        assertEquals(1, rig.attempts, "closed: nothing")
    }

    @Test
    fun `the user's Connect still tries while halted`() {
        rig.policy.sessionOpened()
        halt = true
        rig.failedAttempt()
        rig.policy.connectRequested()
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.ERROR)
        assertEquals(0, rig.timer.armed, "still halted after the user's try: no timer")
    }

    @Test
    fun `a halt check that throws counts as not halted`() {
        rig.policy.halted = { error("planted") }
        rig.policy.sessionOpened()
        rig.failedAttempt()
        assertEquals(2_000L, rig.policy.nextDelayMs.value)
    }
}
