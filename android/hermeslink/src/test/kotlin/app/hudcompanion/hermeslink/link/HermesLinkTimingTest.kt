// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.link.session.Frames
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * T1.24h, items 8 and 9 (REV SF-1 items 3 and 5): `decided` runs owner code on the session's timer thread
 * and never sleeps the wait (G2), and the real step-1 hook returns at once while another thread sends (lock order).
 */
class HermesLinkTimingTest {
    @TempDir
    lateinit var dir: File

    private var rig: LinkRig? = null

    @AfterEach
    fun tearDown() {
        rig?.close() // bounded: a planted deadlock fails here instead of hanging
    }

    /** Records each scheduled wait's thread and time, and runs only the first one at once on its own thread. */
    private class AtOnce : WaitScheduler {
        val calls = CopyOnWriteArrayList<Pair<String, Long>>()

        override fun after(
            delay: Duration,
            task: Runnable,
        ) {
            calls.add(Thread.currentThread().name to System.nanoTime())
            if (calls.size == 1) thread(isDaemon = true) { task.run() }
        }
    }

    @Test
    fun `G2 connection 1's decided runs on link-timer and connection 2 ends soon after - no slept wait`() {
        val waits = AtOnce()
        val r = LinkRig(dir, scheduler = waits, keys = RigSetup(welcomeTimeout = Duration.ofMillis(WELCOME_MS)))
        rig = r
        r.script { } // silent: no welcome
        r.script { }
        r.link.start()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (waits.calls.size < 2 && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertEquals(2, waits.calls.size, "two connection ends")
        assertEquals("link-timer", waits.calls[0].first, "decided ran on the session's timer")
        val gap = TimeUnit.NANOSECONDS.toMillis(waits.calls[1].second - waits.calls[0].second)
        assertTrue(gap < GAP_MS, "connection 2 ended $gap ms after connection 1: the wait was slept")
    }

    @Test
    fun `lock order - the step-1 hook returns at once while another thread sends`() {
        val r = LinkRig(dir).also { rig = it }
        val stepZero = AtomicLong()
        val stepOneDone = AtomicLong()
        r.wiring.sequence.register(RevocationStep.PERSIST_FLAG) { stepZero.set(System.nanoTime()) }
        r.wiring.sequence.register(RevocationStep.STOP_SENDING) { stepOneDone.set(System.nanoTime()) }
        val sending = CountDownLatch(1)
        r.script {
            it.send(Frames.welcome(1))
            sending.await(WAIT_S, TimeUnit.SECONDS)
            it.close(CLOSE_REVOKED, "")
        }
        r.link.start()
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!r.link.state.value.connected && System.nanoTime() < until) Thread.sleep(POLL_MS)
        val sends = AtomicInteger()
        val sender =
            thread(isDaemon = true) {
                while (r.link.send("x") != null || sends.get() == 0) {
                    sends.incrementAndGet()
                    sending.countDown()
                    Thread.sleep(1)
                }
            }
        val hookUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (stepOneDone.get() == 0L && System.nanoTime() < hookUntil) Thread.sleep(POLL_MS)
        assertTrue(stepOneDone.get() != 0L, "the step-1 hook did not return within $WAIT_S s: it blocks (a deadlock)")
        r.waitForState(LinkState.REVOKED)
        sender.join(TimeUnit.SECONDS.toMillis(1))
        assertTrue(!sender.isAlive, "send returned null within 1 s of the revocation")
        val hookMs = TimeUnit.NANOSECONDS.toMillis(stepOneDone.get() - stepZero.get())
        assertTrue(hookMs < HOOK_MS, "the step-1 hook took $hookMs ms")
    }

    private companion object {
        const val WELCOME_MS = 200L
        const val GAP_MS = 900L
        const val HOOK_MS = 100L
        const val WAIT_S = 5L
        const val POLL_MS = 10L
        const val CLOSE_REVOKED = 4403
    }
}
