// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.343: the controller as the `LinkService` session. `open` starts the link (once while open), `close` (the `Stop`
 * action) stops it and releases the glasses adapter, a second `open` starts the same link again without a second
 * collector, and the service hears `ended` when there is no link (not enrolled, revoked flag: SAT-PL-83) or the link
 * reached `REVOKED`.
 */
class ProtoSessionTest {
    private val rig = ProtoRig()
    private val ended = AtomicInteger()

    @AfterEach
    fun close() = rig.close()

    @Test
    fun `open starts the link once, close stops it and releases the glasses, open again starts it again`() {
        rig.controller.open { ended.incrementAndGet() }
        rig.await("started") { rig.link.startThreads.size == 1 }
        rig.controller.open { ended.incrementAndGet() }
        rig.controller.connectGlasses()
        rig.await("glasses connect") { rig.events.any { it.endsWith(":connect") } }
        rig.settle()
        assertEquals(1, rig.link.startThreads.size, "an open session started the link twice")

        rig.controller.close()
        rig.await("stopped") { rig.link.stops.get() == 1 }
        rig.await("released") { rig.events.any { it.endsWith(":release") } }
        rig.await("glasses down") { rig.controller.ui.value.glasses == GlassesTextState.DISCONNECTED }

        rig.controller.open { ended.incrementAndGet() }
        rig.await("started again") { rig.link.startThreads.size == 2 }
        rig.linkUp()
        rig.link.answer("one")
        rig.await("answer") { rig.controller.ui.value.answer == "one" }
        rig.settle()
        assertEquals(1, rig.controller.ui.value.entries.size, "a second collector took the answer twice or not at all")
        assertEquals(0, ended.get())
    }

    @Test
    fun `no link from the owner ends the session and starts nothing`() {
        val worker = Executors.newSingleThreadExecutor()
        val main = Executors.newSingleThreadExecutor()
        try {
            val dispatchers = ProtoDispatchers(main.asCoroutineDispatcher(), worker.asCoroutineDispatcher())
            val glasses = ProtoGlasses({ FakeGlassesText() }, CoroutineScope(SupervisorJob() + dispatchers.main))
            val none = ProtoController({ null }, glasses, dispatchers)
            none.open { ended.incrementAndGet() }
            rig.await("ended") { ended.get() == 1 }
            assertTrue(!none.ui.value.available)
        } finally {
            worker.shutdownNow()
            main.shutdownNow()
        }
    }

    @Test
    fun `a revoked link ends the session once`() {
        rig.controller.open { ended.incrementAndGet() }
        rig.await("started") { rig.link.startThreads.size == 1 }
        rig.link.status.value = LinkStatus(state = LinkState.REVOKED)
        rig.await("ended") { ended.get() == 1 }
        rig.link.status.value = LinkStatus()
        rig.link.status.value = LinkStatus(state = LinkState.REVOKED)
        rig.settle()
        assertEquals(1, ended.get())
    }
}
