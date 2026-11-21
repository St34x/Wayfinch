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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.343, the session against `Stop` at the wrong moment: `LinkService` calls `close` on its worker right after an
 * `open` that returned at once, while the controller is still asking the link owner for the link (the owner reads the
 * stores and the Keystore). A `Stop` in that window must not leave a started link behind: no service owns it any more.
 */
class ProtoSessionRaceTest {
    private val rig = ProtoRig()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Executors.newSingleThreadExecutor()
    private val asked = CountDownLatch(1)
    private val release = CountDownLatch(1)

    private fun gated(): ProtoController {
        val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker.asCoroutineDispatcher())
        val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
        val owner = {
            asked.countDown()
            release.await(WAIT_S, TimeUnit.SECONDS)
            rig.link
        }
        return ProtoController(owner, glasses, dispatchers)
    }

    @AfterEach
    fun close() {
        release.countDown()
        worker.shutdownNow()
        main.shutdownNow()
        rig.close()
    }

    @Test
    fun `a Stop while the owner is still being asked leaves no started link`() {
        val session = gated()
        session.open { }
        assertTrue(asked.await(WAIT_S, TimeUnit.SECONDS), "the controller never asked the owner")
        session.close()
        release.countDown()
        rig.settle()
        Thread.sleep(SETTLE_MS)
        val running = rig.link.startThreads.size - rig.link.stops.get()
        val starts = rig.link.startThreads.size
        assertEquals(0, running, "the link was started after Stop and never stopped (starts=$starts)")
    }

    @Test
    fun `a Stop after the link started stops it exactly once`() {
        val session = gated()
        val ends = AtomicInteger()
        session.open { ends.incrementAndGet() }
        release.countDown()
        rig.await("started") { rig.link.startThreads.size == 1 }
        session.close()
        session.close()
        rig.await("stopped") { rig.link.stops.get() >= 1 }
        rig.settle()
        assertEquals(1, rig.link.stops.get(), "a second Stop stopped the link twice")
        assertEquals(0, ends.get())
    }

    private companion object {
        const val WAIT_S = 5L
        const val SETTLE_MS = 300L
    }
}
