// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/**
 * T1.343 R2-1: a `Stop` after the owner returned the link but before the link started (the controller has marked it
 * started and is wiring the screen's collectors). The last call is the `Stop`, so no started link may stay behind.
 * The gate holds the worker inside that window: the first dispatch to the main thread made from the worker blocks
 * (the thread name may carry the coroutine debug suffix " @coroutine#n").
 */
class ProtoSessionStartRaceTest {
    private val rig = ProtoRig()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, WORKER) }
    private val main = Executors.newSingleThreadExecutor()
    private val inWindow = CountDownLatch(1)
    private val release = CountDownLatch(1)

    /** The main dispatcher; the worker's first dispatch to it waits for [release] (the start window). */
    private inner class Gate(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (Thread.currentThread().name.startsWith(WORKER) && inWindow.count > 0) {
                inWindow.countDown()
                release.await(WAIT_S, TimeUnit.SECONDS)
            }
            inner.dispatch(context, block)
        }
    }

    @AfterEach
    fun close() {
        release.countDown()
        worker.shutdownNow()
        main.shutdownNow()
        rig.close()
    }

    @Test
    fun `a Stop between the lookup and the link start leaves no started link`() {
        val dispatchers = ProtoDispatchers(Gate(main.asCoroutineDispatcher()), worker.asCoroutineDispatcher())
        val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
        val session = ProtoController({ rig.link }, glasses, dispatchers)
        session.open { }
        assertTrue(inWindow.await(WAIT_S, TimeUnit.SECONDS), "the worker never reached the start window")
        session.close()
        release.countDown()
        rig.await("the start ran") { rig.link.startThreads.size == 1 }
        Thread.sleep(SETTLE_MS)
        rig.settle()
        val starts = rig.link.startThreads.size
        val stops = rig.link.stops.get()
        assertEquals(0, starts - stops, "a Stop in the start window was lost (starts=$starts stops=$stops)")
    }

    @Test
    fun `a Stop and a new open in the start window end with the link running`() {
        val dispatchers = ProtoDispatchers(Gate(main.asCoroutineDispatcher()), worker.asCoroutineDispatcher())
        val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
        val session = ProtoController({ rig.link }, glasses, dispatchers)
        session.open { }
        assertTrue(inWindow.await(WAIT_S, TimeUnit.SECONDS), "the worker never reached the start window")
        session.close()
        session.open { }
        release.countDown()
        rig.await("the second start ran") { rig.link.startThreads.size == 2 }
        Thread.sleep(SETTLE_MS)
        rig.settle()
        val running = rig.link.startThreads.size - rig.link.stops.get()
        assertEquals(1, running, "the last call was open, but the link is not running exactly once")
        session.close()
        rig.await("the final Stop stopped it") { rig.link.stops.get() == 2 }
    }

    private companion object {
        const val WORKER = "proto-test-worker"
        const val WAIT_S = 5L
        const val SETTLE_MS = 300L
    }
}
