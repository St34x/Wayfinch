// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random

/** A timer that counts: [live] pending now, [peak] the most that were ever pending together. */
internal class CountingTimer : ReconnectTimer {
    private class Entry(
        val due: Long,
        val run: () -> Unit,
    )

    private val entries = mutableListOf<Entry>()
    var now = 0L
        private set
    var created = 0
        private set
    var peak = 0
        private set
    val live: Int get() = entries.size

    override fun after(
        delayMs: Long,
        run: () -> Unit,
    ): () -> Unit {
        val entry = Entry(now + delayMs, run)
        entries += entry
        created++
        peak = maxOf(peak, entries.size)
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

    /** The delay until the one pending timer is due, or null. */
    fun nextIn(): Long? = entries.singleOrNull()?.let { it.due - now }
}

/** The policy beside a counting timer and a clock of its own (it may jump); [attempt] may be replaced by a test. */
internal class InvariantRig(
    wished: Boolean = true,
) {
    val timer = CountingTimer()
    val wish = MemoryWish(wished)
    var clockMs = 0L
    var attempts = 0
    var onAttempt: () -> Unit = {}
    val policy =
        GlassesReconnect({ clockMs }, timer, wish) {
            attempts++
            onAttempt()
        }

    fun state(next: GlassesTextState) = policy.onState(next)

    fun failedAttempt() {
        state(GlassesTextState.CONNECTING)
        state(GlassesTextState.ERROR)
    }

    /** Both the timer and the clock move: time passes for both. */
    fun pass(ms: Long) {
        clockMs += ms
        timer.advance(ms)
    }
}

class GlassesReconnectInvariantsTest {
    private val states = GlassesTextState.entries

    @Test
    fun `rapid lost connected lost never holds two timers or runs two attempts at once`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        repeat(50) {
            rig.state(GlassesTextState.CONNECTING)
            rig.state(GlassesTextState.CONNECTED)
            rig.state(GlassesTextState.DISCONNECTED)
            rig.state(GlassesTextState.DISCONNECTED)
            rig.state(GlassesTextState.CONNECTED)
            rig.state(GlassesTextState.ERROR)
            assertTrue(rig.timer.live <= 1, "at most one timer, round $it")
        }
        assertEquals(1, rig.timer.peak, "never two timers pending together")
        val before = rig.attempts
        rig.state(GlassesTextState.CONNECTING)
        rig.pass(600_000)
        assertEquals(before, rig.attempts, "an attempt in flight: the timer is gone and no second attempt starts")
    }

    @Test
    fun `random calls in any order keep one timer and attempt only when started, not away and idle`() {
        repeat(40) { seed ->
            val random = Random(seed.toLong())
            val rig = InvariantRig(wished = random.nextBoolean())
            var seen = GlassesTextState.DISCONNECTED
            var running = false
            var away = false
            rig.onAttempt = {
                assertTrue(running, "seed $seed: an attempt while stopped")
                assertFalse(away, "seed $seed: an attempt while away")
                assertTrue(
                    seen == GlassesTextState.DISCONNECTED || seen == GlassesTextState.ERROR,
                    "seed $seed: an attempt while the policy saw $seen",
                )
            }
            repeat(300) {
                when (random.nextInt(8)) {
                    0 -> {
                        if (rig.wish.wanted) {
                            running = true
                            away = false
                        }
                        rig.policy.sessionOpened()
                    }

                    1 -> {
                        running = false
                        rig.policy.sessionClosed()
                    }

                    2 -> {
                        running = true
                        away = false
                        rig.policy.connectRequested()
                    }

                    3 -> {
                        running = false
                        rig.policy.giveUp()
                    }

                    4 -> {
                        away = random.nextBoolean()
                        rig.policy.setAway(away)
                    }

                    5 -> {
                        seen = states[random.nextInt(states.size)]
                        rig.state(seen)
                    }

                    else -> {
                        rig.pass(random.nextInt(70_000).toLong())
                    }
                }
                assertTrue(rig.timer.live <= 1, "seed $seed: two timers pending")
            }
            assertTrue(rig.timer.peak <= 1, "seed $seed: peak ${rig.timer.peak}")
        }
    }

    @Test
    fun `stop during a pending attempt cancels it and nothing fires later`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.failedAttempt()
        assertEquals(1, rig.timer.live)
        rig.pass(1_999)
        rig.policy.sessionClosed()
        assertEquals(0, rig.timer.live)
        rig.pass(3_600_000)
        assertEquals(1, rig.attempts)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.state(GlassesTextState.ERROR)
        assertEquals(0, rig.timer.live, "state events after Stop arm nothing")
        assertTrue(rig.wish.wanted, "Stop keeps the wish")
    }

    @Test
    fun `stop while an attempt is in flight leaves no timer when the attempt later fails`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.policy.sessionClosed()
        rig.state(GlassesTextState.ERROR)
        rig.pass(3_600_000)
        assertEquals(1, rig.attempts)
        assertEquals(0, rig.timer.live)
    }

    @Test
    fun `give up during a pending attempt clears the wish and no later open reconnects`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.policy.giveUp()
        assertFalse(rig.wish.wanted)
        rig.pass(3_600_000)
        assertEquals(1, rig.attempts)
        rig.policy.sessionOpened()
        assertEquals(1, rig.attempts, "no wish: an open leaves the glasses alone")
        assertEquals(0, rig.timer.live)
    }

    @Test
    fun `away cancels the pending attempt, state events arm nothing, back in range tries once at 2 seconds`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        repeat(6) {
            rig.failedAttempt()
            rig.timer.nextIn()?.let { rig.pass(it) }
        }
        val before = rig.attempts
        rig.failedAttempt()
        assertEquals(10_000L, rig.timer.nextIn(), "the backoff reached its 10 s step")
        rig.policy.setAway(true)
        assertEquals(0, rig.timer.live)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.state(GlassesTextState.ERROR)
        rig.policy.setAway(true)
        rig.pass(3_600_000)
        assertEquals(before, rig.attempts, "no attempt while away")
        rig.policy.setAway(false)
        assertEquals(before + 1, rig.attempts, "back in range: exactly one attempt at once")
        assertEquals(1, rig.timer.live)
        assertEquals(2_000L, rig.timer.nextIn(), "and the waits start again at 2 s")
        rig.state(GlassesTextState.CONNECTING)
        rig.policy.setAway(false)
        assertEquals(before + 1, rig.attempts, "a second 'back in range' while the attempt runs adds none")
    }

    @Test
    fun `back in range while connected or connecting makes no attempt`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.state(GlassesTextState.CONNECTING)
        rig.policy.setAway(true)
        rig.policy.setAway(false)
        assertEquals(1, rig.attempts)
        rig.state(GlassesTextState.CONNECTED)
        rig.policy.setAway(true)
        rig.policy.setAway(false)
        assertEquals(1, rig.attempts)
        assertEquals(0, rig.timer.live)
    }

    @Test
    fun `presence changes with no session started attempt nothing`() {
        val rig = InvariantRig(wished = false)
        rig.policy.setAway(true)
        rig.policy.setAway(false)
        rig.pass(600_000)
        assertEquals(0, rig.attempts)
        assertEquals(0, rig.timer.created)
    }

    @Test
    fun `a clock that jumps forward or back never changes the length of a wait`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        rig.clockMs += 86_400_000L
        rig.failedAttempt()
        assertEquals(2_000L, rig.timer.nextIn(), "a day passed on the clock, not on the timer: still 2 s")
        rig.timer.advance(2_000)
        rig.clockMs -= 5_000_000L
        rig.failedAttempt()
        assertEquals(6_000L, rig.timer.nextIn(), "the clock went back: the wait still grows")
    }

    @Test
    fun `a clock that goes back while connected never resets the backoff and never throws`() {
        val rig = InvariantRig()
        rig.clockMs = 1_000_000L
        rig.policy.sessionOpened()
        rig.failedAttempt()
        rig.pass(2_000)
        rig.failedAttempt()
        rig.pass(6_000)
        rig.state(GlassesTextState.CONNECTED)
        rig.clockMs = 5L
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(10_000L, rig.timer.nextIn(), "the clock ran backwards: not 30 s up, the backoff stays")
    }

    @Test
    fun `sixty seconds up resets after the cap, shorter stays at the cap, each stretch counts alone`() {
        val rig = InvariantRig()
        rig.policy.sessionOpened()
        repeat(8) {
            rig.failedAttempt()
            rig.timer.nextIn()?.let { rig.pass(it) }
        }
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.pass(15_000)
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(10_000L, rig.timer.nextIn(), "15 s up: still at 10 s")
        rig.pass(10_000)
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.pass(15_000)
        rig.state(GlassesTextState.DISCONNECTED)
        assertEquals(10_000L, rig.timer.nextIn(), "15 s + 15 s in two stretches is not 30 s up")
        rig.pass(10_000)
        rig.state(GlassesTextState.CONNECTING)
        rig.state(GlassesTextState.CONNECTED)
        rig.pass(30_000)
        rig.state(GlassesTextState.ERROR)
        assertEquals(2_000L, rig.timer.nextIn(), "30 s up: back to 2 s")
    }

    @Test
    fun `with no wish and no connect request the state events arm nothing`() {
        val rig = InvariantRig(wished = false)
        rig.state(GlassesTextState.ERROR)
        rig.state(GlassesTextState.DISCONNECTED)
        rig.pass(600_000)
        assertEquals(0, rig.attempts)
        assertEquals(0, rig.timer.created)
    }
}
