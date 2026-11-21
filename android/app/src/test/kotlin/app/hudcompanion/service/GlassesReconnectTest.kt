// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A clock and a timer in one: [advance] moves time and runs the due timers in order; [armed] counts the live ones. */
internal class ManualTimer : ReconnectTimer {
    private class Entry(
        val due: Long,
        val run: () -> Unit,
    )

    private val entries = mutableListOf<Entry>()
    var now = 0L
        private set
    val armed: Int get() = entries.size

    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val entry = Entry(now + delayMs, run)
        entries += entry
        return { entries.remove(entry) }
    }

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val next = entries.filter { it.due <= end }.minByOrNull { it.due } ?: break
            entries.remove(next)
            now = next.due
            next.run()
        }
        now = end
    }
}

internal class MemoryWish(
    override var wanted: Boolean = false,
) : GlassesWishStore

/** The policy on a fake clock: [attempts] counts connect calls; the test plays the adapter by calling [state]. */
internal class ReconnectRig(
    wished: Boolean = false,
) {
    val timer = ManualTimer()
    val wish = MemoryWish(wished)
    var attempts = 0
    val policy = GlassesReconnect({ timer.now }, timer, wish) { attempts++ }

    fun state(next: GlassesTextState) = policy.onState(next)

    /** An attempt as the adapter shows it when the glasses are off: CONNECTING, then back to ERROR. */
    fun failedAttempt() {
        state(GlassesTextState.CONNECTING)
        state(GlassesTextState.ERROR)
    }

    /** The next attempt comes exactly [ms] from now: none a millisecond earlier, one at [ms]. */
    fun nextAttemptIn(ms: Long) {
        val before = attempts
        timer.advance(ms - 1)
        assertEquals(before, attempts, "no attempt before $ms ms")
        timer.advance(1)
        assertEquals(before + 1, attempts, "one attempt at $ms ms")
    }
}

class GlassesReconnectTest {
    private val rig = ReconnectRig(wished = true)

    @Test
    fun `the delays are 2, 6, 10 and then 10 seconds`() {
        rig.policy.sessionOpened()
        assertEquals(1, rig.attempts, "the session open connects at once")
        listOf(2, 6, 10, 10, 10, 10, 10, 10).forEach { seconds ->
            rig.failedAttempt()
            rig.nextAttemptIn(seconds * 1_000L)
        }
    }

    @Test
    fun `a drop gives reconnecting then up`() {
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(1, rig.attempts)
        rig.nextAttemptIn(2_000)
        rig.state(GlassesTextState.CONNECTING)
        assertEquals(0, rig.timer.armed, "no timer while an attempt is in flight")
        rig.state(GlassesTextState.CONNECTED)
        rig.timer.advance(600_000)
        assertEquals(2, rig.attempts, "no attempt while connected")
    }

    @Test
    fun `the delay starts again at 2 seconds after 30 seconds up and not after less`() {
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.nextAttemptIn(2_000)
        rig.failedAttempt()
        rig.nextAttemptIn(6_000)
        rig.state(GlassesTextState.CONNECTED)
        rig.timer.advance(29_999)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.nextAttemptIn(10_000) // 29.999 s up keeps the backoff
        rig.state(GlassesTextState.CONNECTED)
        rig.timer.advance(30_000)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.nextAttemptIn(2_000) // 30 s up resets it
    }

    @Test
    fun `no attempt while paused or stopped and one attempt when the glasses are back`() {
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.policy.setAway(true)
        rig.timer.advance(600_000)
        assertEquals(1, rig.attempts, "paused: none")
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(0, rig.timer.armed, "paused: a state event arms nothing")
        rig.policy.setAway(false)
        assertEquals(2, rig.attempts, "in range: an attempt at once")
        rig.policy.sessionClosed()
        rig.timer.advance(600_000)
        rig.state(GlassesTextState.ERROR)
        rig.timer.advance(600_000)
        assertEquals(2, rig.attempts, "stopped: none")
        assertEquals(0, rig.timer.armed)
    }

    @Test
    fun `never two timers and never two attempts at once`() {
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.state(GlassesTextState.ERROR)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.state(GlassesTextState.ERROR)
        assertEquals(1, rig.timer.armed, "repeated idle states keep one timer")
        rig.state(GlassesTextState.CONNECTING)
        rig.policy.setAway(false)
        rig.policy.sessionOpened()
        assertEquals(1, rig.attempts, "an attempt is in flight: no second one")
        rig.timer.advance(600_000)
        assertEquals(1, rig.attempts)
    }

    @Test
    fun `an attempt whose states never reach the policy is retried by the timer armed with it`() {
        rig.policy.sessionOpened()
        rig.nextAttemptIn(2_000)
        rig.nextAttemptIn(6_000)
        assertEquals(1, rig.timer.armed, "the chain goes on with one timer")
    }

    @Test
    fun `the session open connects only when the user wants the glasses and give up clears the wish`() {
        val none = ReconnectRig(wished = false)
        none.policy.sessionOpened()
        none.timer.advance(600_000)
        assertEquals(0, none.attempts)
        none.policy.connectRequested()
        assertTrue(none.wish.wanted)
        assertEquals(1, none.timer.armed, "the user's own connect is watched")
        none.policy.giveUp()
        assertFalse(none.wish.wanted)
        none.timer.advance(600_000)
        assertEquals(0, none.attempts, "give up: no retries")
        none.policy.sessionOpened()
        assertEquals(0, none.attempts, "and none after a restart")
    }

    @Test
    fun `stop keeps the wish and the next session open connects again`() {
        rig.policy.sessionOpened()
        rig.policy.sessionClosed()
        assertTrue(rig.wish.wanted)
        rig.policy.sessionOpened()
        assertEquals(2, rig.attempts)
    }

    @Test
    fun `the backoff stays at 10 seconds and keeps the step after a short uptime`() {
        val clock = ManualTimer()
        val backoff = GlassesBackoff({ clock.now })
        val seen = (1..500).map { backoff.delayMs().also { backoff.fired() } }
        assertEquals(listOf(2_000L, 6_000L, 10_000L), seen.take(3))
        assertEquals(setOf(10_000L), seen.drop(2).toSet())
        backoff.up()
        clock.advance(29_999)
        backoff.down()
        assertEquals(10_000L, backoff.delayMs(), "29.999 s up: no reset")
        backoff.up()
        clock.advance(30_000)
        backoff.down()
        assertEquals(2_000L, backoff.delayMs(), "30 s up: reset")
    }
}
