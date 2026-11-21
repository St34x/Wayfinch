// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.371 [operator 2026-11-04]: the session after a revocation. `REVOKED` marks the session revoked (what the link
 * service reads to clear the wish), ends it once and starts nothing again; while the owner has no link (the revoked
 * flag) a new open ends at once with no start; after a new enrolment the owner's new link clears the mark and sends
 * (R339-I8: the old dead link is not kept until the process restarts). Planted negative: the old link object stays
 * revoked.
 */
class ProtoRevokeReenrolTest {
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

    private fun revokedOnce() {
        answers += old
        controller.open { ends.incrementAndGet() }
        await("old link started") { old.startThreads.size == 1 }
        old.status.value = LinkStatus(LinkState.REVOKED)
        await("revoked and ended") { controller.revoked && ends.get() == 1 }
    }

    @Test
    fun `REVOKED marks the session revoked, ends it once and asks the owner no more`() {
        revokedOnce()
        Thread.sleep(SETTLE_MS)
        assertEquals(1, ends.get(), "ended once")
        assertEquals(1, asks.get(), "no new lookup: no reconnect with the dead identity")
        assertEquals(1, old.startThreads.size, "the old link was not started again")
        val shown = controller.ui.value
        assertTrue(shown.entries.isEmpty(), "history erased")
    }

    @Test
    fun `while the owner has no link a new open ends at once and starts nothing`() {
        revokedOnce()
        controller.close() // the service closes the ended session
        controller.open { ends.incrementAndGet() }
        await("ended again") { ends.get() == 2 }
        assertEquals(1, old.startThreads.size)
        assertTrue(controller.revoked, "still revoked: no new identity yet")
        assertFalse(controller.canSend("hi"))
    }

    @Test
    fun `a new link after a new enrolment clears the mark and sends`() {
        revokedOnce()
        controller.close()
        answers += fresh
        controller.open { ends.incrementAndGet() }
        await("fresh link started") { fresh.startThreads.size == 1 }
        await("mark cleared") { !controller.revoked }
        fresh.status.value = LinkStatus(connected = true)
        await("can send") { controller.canSend("hi") }
        assertTrue(controller.send("hi"))
        assertEquals(listOf("hi"), fresh.sent)
        assertTrue(old.sent.isEmpty(), "nothing went over the revoked link")
    }

    @Test
    fun `planted negative - the old link object up again stays revoked`() {
        revokedOnce()
        controller.close()
        answers += old
        controller.open { ends.incrementAndGet() }
        await("old link started again") { old.startThreads.size == 2 }
        old.status.value = LinkStatus(connected = true)
        Thread.sleep(SETTLE_MS)
        assertTrue(controller.revoked)
        assertFalse(controller.canSend("hi"))
    }

    private companion object {
        const val WAIT_S = 5L
        const val POLL_MS = 5L
        const val SETTLE_MS = 300L
    }
}
