// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.generated.MsgOutBody
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random

/**
 * The controller serialises the worker body of `open` (lookup, `start()`, kept check, self-stop): model-based and
 * stress checks on the production worker (`Dispatchers.IO`) against a link that behaves like `HermesLink` (one object
 * per process; `start()` sets `running` first and is a no-op while it is set; `stop()` halts) behind a NEW wrapper per
 * lookup (as `ProtoProcess` does). The oracle is the last request: Start ends running, Stop ends stopped; no two
 * starts overlap; the main thread and `close` never wait for a held start; nothing stays busy (no deadlock).
 */
class ProtoControllerSerialStartTest {
    /** The one `HermesLink`: [running] is set first; the first real start can be held (the store read). */
    private class OneLink {
        private val lock = Any()
        private var running = false
        private val inStart = AtomicInteger()
        val maxInStart = AtomicInteger()
        val startCalls = AtomicInteger()
        val holdStart = AtomicReference<CountDownLatch?>(null)
        val holdEntered = CountDownLatch(1)

        @Volatile
        var jitterMs = 0L

        fun isRunning(): Boolean = synchronized(lock) { running }

        fun start() {
            startCalls.incrementAndGet()
            maxInStart.accumulateAndGet(inStart.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                if (markRunning()) slowPart()
            } finally {
                inStart.decrementAndGet()
            }
        }

        /** True for the call that really starts; false while the link already runs (the no-op of `HermesLink`). */
        private fun markRunning(): Boolean =
            synchronized(lock) {
                val first = !running
                running = true
                first
            }

        private fun slowPart() {
            holdStart.getAndSet(null)?.let {
                holdEntered.countDown()
                it.await(WAIT_S, TimeUnit.SECONDS)
            }
            if (jitterMs > 0) Thread.sleep(jitterMs)
        }

        fun stop() = synchronized(lock) { running = false }
    }

    /** What `HermesProtoLink` is to `HermesLink`. */
    private class Wrapper(
        private val link: OneLink,
    ) : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus())
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() = link.start()

        override fun stop() = link.stop()

        override fun send(text: String): String? = null
    }

    /** The production worker plus a count of the blocks queued or running (a coroutine waiting on the lock is none). */
    private class Counting(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val pending = AtomicInteger()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            pending.incrementAndGet()
            inner.dispatch(
                context,
                Runnable {
                    try {
                        block.run()
                    } finally {
                        pending.decrementAndGet()
                    }
                },
            )
        }
    }

    private val main = Executors.newSingleThreadExecutor { Thread(it, MAIN) }

    @AfterEach
    fun close() {
        main.shutdownNow()
    }

    /** One controller over its own link; the first [refusals] lookups return no link. */
    private inner class Rig(
        refusals: Int = 0,
    ) {
        val link = OneLink()
        val worker = Counting(Dispatchers.IO)
        val holdLookup = AtomicReference<CountDownLatch?>(null)
        val lookupEntered = CountDownLatch(1)
        val ended = AtomicInteger()
        private val lookups = AtomicInteger()
        private val inLookup = AtomicInteger()
        val maxInLookup = AtomicInteger()
        val session: ProtoController

        init {
            val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker)
            val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
            session = ProtoController({ lookup(refusals) }, glasses, dispatchers)
        }

        private fun lookup(refusals: Int): ProtoLink? {
            maxInLookup.accumulateAndGet(inLookup.incrementAndGet()) { a, b -> maxOf(a, b) }
            try {
                holdLookup.getAndSet(null)?.let {
                    lookupEntered.countDown()
                    it.await(WAIT_S, TimeUnit.SECONDS)
                }
                return if (lookups.incrementAndGet() <= refusals) null else Wrapper(link)
            } finally {
                inLookup.decrementAndGet()
            }
        }

        /** Waits until the worker has nothing queued or running; a hang fails with the pool's stacks. */
        fun settle(what: String) {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(SETTLE_S)
            var calm = 0
            while (calm < CALM_READS) {
                if (System.nanoTime() > until) fail<Unit>("$what: the worker is still busy\n${poolStacks()}")
                calm = if (worker.pending.get() == 0) calm + 1 else 0
                Thread.sleep(1)
            }
        }

        fun check(
            what: String,
            wantRunning: Boolean,
        ) {
            settle(what)
            assertEquals(wantRunning, link.isRunning(), "$what: the last request decides (open = running)")
            assertTrue(link.maxInStart.get() <= 1, "$what: two start() calls overlapped (${link.maxInStart.get()})")
            assertTrue(maxInLookup.get() <= 1, "$what: two lookups overlapped (${maxInLookup.get()})")
        }
    }

    @Test
    fun `random open and close sequences end in the state of the last request`() {
        repeat(SEQUENCES) { seed ->
            val random = Random(seed)
            val rig = Rig()
            rig.link.jitterMs = random.nextLong(0, JITTER_MS)
            var wantRunning = false
            repeat(random.nextInt(2, MAX_OPS)) {
                wantRunning = random.nextBoolean()
                if (wantRunning) rig.session.open { } else rig.session.close()
                if (random.nextInt(3) == 0) Thread.sleep(random.nextLong(0, JITTER_MS))
            }
            rig.check("sequence seed=$seed", wantRunning)
        }
    }

    @Test
    fun `rapid stop during a held lookup or a held start ends in the state of the last request`() {
        repeat(LOOPS) { i ->
            val rig = Rig()
            val latch = CountDownLatch(1)
            val heldStart = i % 2 == 0
            if (heldStart) rig.link.holdStart.set(latch) else rig.holdLookup.set(latch)
            rig.session.open { }
            val entered = if (heldStart) rig.link.holdEntered else rig.lookupEntered
            assertTrue(entered.await(WAIT_S, TimeUnit.SECONDS), "iteration $i: the first open never got in")
            rig.session.close()
            rig.session.open { }
            rig.session.close()
            rig.session.open { }
            val endsOpen = i % 4 < 2
            if (!endsOpen) rig.session.close()
            latch.countDown()
            rig.check("loop $i heldStart=$heldStart endsOpen=$endsOpen", endsOpen)
        }
    }

    @Test
    fun `callers on several threads leave the link in the state of the final request and nothing stuck`() {
        repeat(HAMMER_LOOPS) { i ->
            val rig = Rig()
            rig.link.jitterMs = (i % 3).toLong()
            val callers =
                List(CALLERS) { c ->
                    Thread {
                        val random = Random(i * CALLERS + c)
                        repeat(HAMMER_OPS) { if (random.nextBoolean()) rig.session.open { } else rig.session.close() }
                    }
                }
            callers.forEach { it.start() }
            callers.forEach { it.join(TimeUnit.SECONDS.toMillis(WAIT_S)) }
            assertTrue(callers.none { it.isAlive }, "loop $i: a caller is stuck in open/close\n${poolStacks()}")
            val endsOpen = i % 2 == 0
            if (endsOpen) rig.session.open { } else rig.session.close()
            rig.check("hammer loop $i endsOpen=$endsOpen", endsOpen)
        }
    }

    @Test
    fun `a held start blocks neither the main thread nor close and the next start waits its turn`() {
        val rig = Rig()
        val latch = CountDownLatch(1)
        rig.link.holdStart.set(latch)
        rig.session.open { }
        assertTrue(rig.link.holdEntered.await(WAIT_S, TimeUnit.SECONDS), "the first start never got in")
        rig.session.close()
        rig.session.open { } // the second body queues behind the first
        val closeMs = onMain { rig.session.close() }
        val openMs = onMain { rig.session.open { } }
        val probeMs = onMain { }
        Thread.sleep(SETTLE_MS)
        assertEquals(1, rig.link.startCalls.get(), "the second start must wait for the first")
        assertTrue(maxOf(closeMs, openMs, probeMs) < MAIN_LIMIT_MS, "main waited: $closeMs/$openMs/$probeMs ms")
        latch.countDown()
        rig.check("held start", true)
    }

    @Test
    fun `an end callback that reopens from inside the locked body does not deadlock`() {
        val rig = Rig(refusals = 1)
        lateinit var ending: () -> Unit
        ending = { if (rig.ended.incrementAndGet() == 1) rig.session.open(ending) }
        rig.session.open(ending)
        rig.check("reopen from the end callback", true)
        assertEquals(1, rig.ended.get(), "the refusal is reported once")
    }

    private fun onMain(block: () -> Unit): Long =
        main
            .submit(
                Callable {
                    val begun = System.nanoTime()
                    block()
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begun)
                },
            ).get(WAIT_S, TimeUnit.SECONDS)

    private fun poolStacks(): String =
        Thread
            .getAllStackTraces()
            .filter { (thread, _) -> thread.name.startsWith(POOL) }
            .entries
            .joinToString("\n") { (thread, frames) ->
                "${thread.name} ${thread.state}: ${frames.take(FRAMES).joinToString(" < ")}"
            }

    private companion object {
        const val MAIN = "qa-main"
        const val POOL = "DefaultDispatcher"
        const val WAIT_S = 5L
        const val SETTLE_S = 20L
        const val SETTLE_MS = 300L
        const val MAIN_LIMIT_MS = 500L
        const val CALM_READS = 3
        const val SEQUENCES = 150
        const val MAX_OPS = 14
        const val JITTER_MS = 3L
        const val LOOPS = 40
        const val HAMMER_LOOPS = 24
        const val CALLERS = 4
        const val HAMMER_OPS = 40
        const val FRAMES = 6
    }
}
