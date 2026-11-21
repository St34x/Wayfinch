// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.protocol.generated.MsgOutBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * SEC-SPEC-18 (I-15, the in-flight half; T1.376b R3-5): Home's Try again tapped 20 times in 2 s in AS-24 (down,
 * retrying by itself), AS-25 (lapsed: `REENROL`, and `ACCESS_DENIED`) and AS-28 (a refused plan): at most one attempt
 * is in flight and exactly one reaches the link, through the real [TryAgain] guard and the real
 * [ProtoController.tryAgainNow], with the link's attempt held open across the whole flood. The tap path asks the link
 * owner (the store-reading lookup, here a spy) not once. `REENROL` takes the link's `tryAgain()`, every other state its
 * `retryNow()`. After the floor a tap is taken again. Planted negative: drop the in-flight check of `TryAgain.tap` ->
 * 20 attempts -> red.
 */
class TryAgainFloodIsOneAttemptTest {
    /** A link whose attempt blocks until [release]; it counts attempts, the most in flight at once and their kind. */
    private class HeldLink(
        initial: LinkStatus,
    ) : ProtoLink {
        val status = MutableStateFlow(initial)
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()
        val started = CountDownLatch(1)
        val kinds = CopyOnWriteArrayList<String>()
        val inFlight = AtomicInteger()
        val most = AtomicInteger()

        @Volatile
        var release = CountDownLatch(0)

        override fun start() = started.countDown()

        override fun stop() = Unit

        override fun send(text: String): String? = null

        override fun retryNow(): Boolean = attempt("retryNow")

        override fun tryAgain(): Boolean = attempt("tryAgain")

        private fun attempt(kind: String): Boolean {
            kinds += kind
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            release.await(WAIT_S, TimeUnit.SECONDS)
            inFlight.decrementAndGet()
            return false
        }
    }

    private val main = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())

    @AfterEach
    fun close() {
        scope.cancel()
        listOf(main, worker).forEach { it.shutdownNow() }
    }

    @Test
    fun `AS-24 down - one retryNow in flight for 20 taps`() =
        flood(LinkStatus(LinkState.NO_CONNECTION, started = true), "retryNow")

    @Test
    fun `AS-25 lapsed REENROL - one tryAgain in flight for 20 taps`() =
        flood(LinkStatus(LinkState.REENROL, started = true), "tryAgain")

    @Test
    fun `AS-25 lapsed ACCESS_DENIED - one retryNow in flight for 20 taps`() =
        flood(LinkStatus(LinkState.ACCESS_DENIED, started = true), "retryNow")

    @Test
    fun `AS-28 refused plan - one retryNow in flight for 20 taps`() =
        flood(LinkStatus(refused = RefuseReason.NO_IDENTITY, started = true), "retryNow")

    @Test
    fun `a connected link takes no attempt and the owner is not asked`() {
        val (link, lookups, controller) = started(LinkStatus(connected = true, started = true))
        val before = lookups.get()
        assertFalse(controller.tryAgainNow())
        assertEquals(emptyList<String>(), link.kinds.toList())
        assertEquals(before, lookups.get())
    }

    private fun flood(
        status: LinkStatus,
        expected: String,
    ) {
        val (link, lookups, controller) = started(status)
        val clock = AtomicLong()
        val guard = TryAgain(worker) { clock.get() }
        val ended = AtomicInteger()
        link.release = CountDownLatch(1)
        val lookupsBefore = lookups.get()
        repeat(TAPS) {
            guard.tap({ controller.tryAgainNow() }) { ended.incrementAndGet() } // 20 taps over 2 s of the link's clock
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(TAP_GAP_MS))
        }
        await("the first attempt reached the link") { link.kinds.size == 1 }
        link.release.countDown()
        await("the attempt ended") { ended.get() == 1 }
        assertEquals(listOf(expected), link.kinds.toList(), "attempts that reached the link")
        assertEquals(1, link.most.get(), "attempts in flight at once")
        assertEquals(lookupsBefore, lookups.get(), "the tap path asked the store-reading owner")
        assertTrue(guard.busy(), "the floor of the attempt holds the button")
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(FLOOR_PLUS_MS))
        assertTrue(guard.tap({ controller.tryAgainNow() }) { ended.incrementAndGet() }, "a tap after the floor")
        await("the second attempt ended") { ended.get() == 2 }
        assertEquals(listOf(expected, expected), link.kinds.toList())
        assertEquals(lookupsBefore, lookups.get())
    }

    private fun started(status: LinkStatus): Triple<HeldLink, AtomicInteger, ProtoController> {
        val link = HeldLink(status)
        val lookups = AtomicInteger()
        val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker.asCoroutineDispatcher())
        val controller =
            ProtoController(
                {
                    lookups.incrementAndGet()
                    link
                },
                ProtoGlasses({ FakeGlassesText() }, scope),
                dispatchers,
            )
        controller.open { }
        assertTrue(link.started.await(WAIT_S, TimeUnit.SECONDS), "the link never started")
        worker.submit {}.get(WAIT_S, TimeUnit.SECONDS) // the open's worker body has set the live link
        assertEquals(1, lookups.get(), "the open asks the owner once")
        return Triple(link, lookups, controller)
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertTrue(condition(), "timed out: $what")
    }

    private companion object {
        const val TAPS = 20
        const val TAP_GAP_MS = 100L
        const val FLOOR_PLUS_MS = 5_001L
        const val WAIT_S = 5L
        const val POLL_MS = 5L
    }
}
