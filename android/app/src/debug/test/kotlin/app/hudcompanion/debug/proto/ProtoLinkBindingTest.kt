// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * T1.339 the binding of the screen to the link owner (A9, SEC R3, I9): the controller asks for its link only in
 * `open()`, on the worker, never on the main thread or at construction; while there is none the screen is not
 * available, the next `open()` asks once more (no retry loop), and a link that comes is started on the worker.
 */
class ProtoLinkBindingTest {
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, MAIN_THREAD) }
    private val workerExecutor = Executors.newSingleThreadExecutor { Thread(it, WORKER) }
    private val main = mainExecutor.asCoroutineDispatcher()
    private val asked = CopyOnWriteArrayList<String>()
    private val link = FakeProtoLink()

    @Volatile
    private var answer: ProtoLink? = null

    private val controller =
        ProtoController(
            {
                asked += Thread.currentThread().name.substringBefore(" @")
                answer
            },
            ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + main)),
            ProtoDispatchers(main, workerExecutor.asCoroutineDispatcher()),
        )

    @AfterEach
    fun close() {
        mainExecutor.shutdownNow()
        workerExecutor.shutdownNow()
    }

    @Test
    fun `the link is asked for on the worker only, again at the next open while there is none`() {
        assertEquals(emptyList<String>(), asked, "asked at construction")
        controller.open()
        await { !controller.ui.value.available }
        assertEquals(listOf(WORKER), asked)
        Thread.sleep(SETTLE_MS)
        assertEquals(1, asked.size, "a retry loop asked again")

        answer = link
        controller.open()
        await { controller.ui.value.available && link.startThreads.isNotEmpty() }
        assertEquals(listOf(WORKER, WORKER), asked)
        assertEquals(listOf(WORKER), link.startThreads.toList())

        controller.open()
        Thread.sleep(SETTLE_MS)
        assertEquals(2, asked.size, "a bound controller asked again")
        assertTrue(MAIN_THREAD !in asked)
    }

    private fun await(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition() && System.nanoTime() < until) Thread.sleep(POLL_MS)
        assertTrue(condition(), "timed out")
    }

    private companion object {
        const val WORKER = "fake-worker"
        const val WAIT_S = 5L
        const val POLL_MS = 5L
        const val SETTLE_MS = 100L
    }
}
