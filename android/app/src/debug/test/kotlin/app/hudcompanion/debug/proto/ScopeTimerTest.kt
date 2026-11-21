// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** The production timer of the glasses side, on a real single-thread dispatcher with short waits. */
class ScopeTimerTest {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "timer-main") }
    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
    private val fired = AtomicInteger()
    private val thread = AtomicReference<String>()

    @AfterEach
    fun close() {
        scope.cancel()
        executor.shutdownNow()
    }

    private fun waitFor(done: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end) {
            if (done()) return true
            Thread.sleep(5)
        }
        return done()
    }

    @Test
    fun `it runs once on its own dispatcher after the delay`() {
        ScopeTimer(scope).after(60) {
            thread.set(Thread.currentThread().name.substringBefore(" @"))
            fired.incrementAndGet()
        }
        assertEquals(0, fired.get(), "not before the delay")
        assertTrue(waitFor { fired.get() == 1 })
        Thread.sleep(150)
        assertEquals(1, fired.get(), "once")
        assertEquals("timer-main", thread.get())
    }

    @Test
    fun `the returned cancel stops it`() {
        val cancel = ScopeTimer(scope).after(150) { fired.incrementAndGet() }
        cancel()
        Thread.sleep(400)
        assertEquals(0, fired.get())
    }

    @Test
    fun `cancelling after it ran does nothing`() {
        val cancel = ScopeTimer(scope).after(20) { fired.incrementAndGet() }
        assertTrue(waitFor { fired.get() == 1 })
        cancel()
        assertEquals(1, fired.get())
    }
}
