// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * SEC-SPEC-02 (T1.376a): the restart path after a re-enrolment swap. The swap stopped the old link (the owner dropped
 * it); `restart` makes a started session ask the owner again and start the link of the new key, once, without an
 * end; a session that is not started asks nothing. Planted negative: a restart that keeps the old link starts nothing.
 */
class ProtoSwapRestartTest {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD) }
    private val old = FakeProtoLink()
    private val fresh = FakeProtoLink()
    private val answers = ConcurrentLinkedQueue<ProtoLink>()
    private val asks = AtomicInteger()
    private val ends = AtomicInteger()

    private val controller: ProtoController by lazy {
        val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker.asCoroutineDispatcher())
        val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
        ProtoController({ answers.poll().also { asks.incrementAndGet() } }, glasses, dispatchers)
    }

    @AfterEach
    fun close() {
        worker.shutdownNow()
        main.shutdownNow()
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        check(condition()) { "timed out: $what" }
    }

    @Test
    fun `after a swap a started session asks the owner again and starts the link of the new key`() {
        answers += old
        controller.open { ends.incrementAndGet() }
        await("old link started") { old.startThreads.size == 1 }
        answers += fresh
        controller.restart()
        await("new link started") { fresh.startThreads.size == 1 }
        Thread.sleep(SETTLE_MS)
        assertEquals(2, asks.get(), "one new lookup")
        assertEquals(1, old.startThreads.size, "the old link is not started again")
        assertEquals(0, ends.get(), "the session did not end")
        controller.close()
        await("the new link stopped by Stop") { fresh.stops.get() == 1 }
    }

    @Test
    fun `a session that is not started asks nothing on a swap`() {
        controller.restart()
        Thread.sleep(SETTLE_MS)
        assertEquals(0, asks.get())
    }

    private companion object {
        const val WAIT_S = 5L
        const val POLL_MS = 5L
        const val SETTLE_MS = 200L
    }
}
