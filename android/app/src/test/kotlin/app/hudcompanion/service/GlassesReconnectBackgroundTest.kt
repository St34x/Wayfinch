// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Spec B-34 / B-35: after 10 min without the glasses the policy stops the direct-connect ladder and waits for them with
 * a background connect (no timer behind it, no time limit); an arm connecting, Bluetooth on, the user's Connect and a
 * session open leave the waiting mode, and the next attempt is a direct one again.
 */
class GlassesReconnectBackgroundTest {
    private val timer = ManualTimer()
    private var background = false
    private val kinds = mutableListOf<Boolean>() // per attempt: true = a background connect
    private val policy =
        GlassesReconnect({ timer.now }, timer, MemoryWish(true)) { kinds += background }.also {
            it.background = { on -> background = on }
        }

    private fun failAndWait() {
        policy.onState(GlassesTextState.CONNECTING)
        policy.onState(GlassesTextState.ERROR)
        timer.advance(checkNotNull(policy.nextDelayMs.value))
    }

    private fun intoWaiting() {
        policy.sessionOpened()
        while (!policy.waitingForGlasses) failAndWait()
    }

    @Test
    fun `after 10 min every attempt is a background connect, in flight with no timer and no time limit`() {
        intoWaiting()
        assertTrue(kinds.last(), "the first attempt after 10 min is a background connect")
        assertTrue(kinds.dropLast(1).none { it }, "the ladder before it dials direct")
        policy.onState(GlassesTextState.CONNECTING)
        assertTrue(policy.inBackground)
        assertEquals(0, timer.armed, "no retry timer behind a background connect")
        val count = kinds.size
        timer.advance(24 * 3_600_000L)
        assertEquals(count, kinds.size, "no time limit: nothing ends or repeats the background connect")
        assertTrue(policy.waitingForGlasses)
        policy.onState(GlassesTextState.ERROR) // the platform gave the background connect up
        assertEquals(10_000L, policy.nextDelayMs.value, "a failed background connect: the ladder's last step")
        timer.advance(10_000)
        assertEquals(count + 1, kinds.size)
        assertTrue(kinds.last(), "and again in the background")
    }

    @Test
    fun `an arm connecting ends the waiting mode and the next drop dials direct`() {
        intoWaiting()
        policy.onState(GlassesTextState.CONNECTING)
        policy.onState(GlassesTextState.CONNECTED)
        assertFalse(background)
        assertFalse(policy.waitingForGlasses)
        assertFalse(policy.inBackground)
        timer.advance(30_000) // up for 30 s: the ladder starts again at 2 s
        policy.onState(GlassesTextState.DISCONNECTED)
        timer.advance(2_000)
        assertFalse(kinds.last(), "the ladder from 2 s, direct")
    }

    @Test
    fun `Bluetooth on, the user's Connect and a session open each leave waiting with a direct attempt`() {
        val exits =
            listOf<(GlassesReconnect) -> Unit>(
                { it.bluetoothOn() },
                { it.sessionOpened() },
                { it.connectRequested() },
            )
        for (exit in exits) {
            intoWaiting()
            policy.onState(GlassesTextState.ERROR)
            exit(policy)
            assertFalse(background, "the flag is down at once")
            assertFalse(policy.waitingForGlasses, "the 10 min start again")
            failAndWait()
            assertFalse(kinds.last(), "the next attempt is direct")
            policy.sessionClosed()
        }
    }

    @Test
    fun `a stop lowers the flag, and only a background connect in flight counts as one`() {
        intoWaiting()
        assertFalse(policy.inBackground, "the attempt has not reached CONNECTING yet")
        policy.onState(GlassesTextState.CONNECTING)
        assertTrue(policy.inBackground)
        policy.sessionClosed()
        assertFalse(background)
        assertFalse(policy.inBackground)
    }
}
