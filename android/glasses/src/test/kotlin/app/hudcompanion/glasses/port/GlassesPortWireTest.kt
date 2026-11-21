// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.RigDriver
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors

/**
 * The port over the real driver and a fake GATT, its display scope on one thread as on the main looper: a declare, the
 * four tile uploads and a text update each leave a gate decision line, the page-up evidence arrives, and nothing the
 * dashboard shows reaches the log.
 */
class GlassesPortWireTest {
    private val display = Executors.newSingleThreadExecutor { Thread(it, "display-test") }
    private val decisionShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")
    private val shown = "Buy milk SECRET-" + System.nanoTime()
    private lateinit var rig: DriverRig
    private lateinit var glasses: G2GlassesText
    private val gateCommands = mutableListOf<Pair<Int, Int>>()

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                RigDriver(DriverRig().also { rig = it })
            }
        rig.setField("displayScope", CoroutineScope(display.asCoroutineDispatcher() + SupervisorJob()))
        val adapterGate = DriverHooks.gate
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                val command = FieldOne.command(payload)
                synchronized(gateCommands) { gateCommands += service to command }
                // the image fragment is about to be written: the glasses' success ACK for it
                if (service == HUB && command == IMAGE_DATA) {
                    (rig.getField("pendingImgAck") as? CompletableDeferred<*>)?.let(::ackSuccess)
                }
                adapterGate.allow(service, payload)
            }
    }

    @AfterEach
    fun tearDown() {
        rig.g2.disconnect()
        display.shutdownNow()
        TestHooks.reset()
    }

    private fun tile(id: String): PageImage {
        val box = home.images.first { it.id == id }.rect
        return PageImage(box.width, box.height, BooleanArray(box.width * box.height) { it % 5 == 0 })
    }

    private fun decisions() = TestHooks.logLines.filter { decisionShape.matches(it) }

    @Test
    fun `declare, four tile uploads and a text update each have a gate decision line, none before the gate`() {
        assertEquals(0, rig.packets().size, "a frame was written before the gate was installed")
        val port = G2GlassesPort(glasses, CoroutineScope(Dispatchers.Unconfined))
        glasses.connect()
        rig.settle()
        val framesBefore = rig.frames().size
        val decisionsBefore = decisions().size
        val gatedBefore = gateCommands.size
        assertEquals(PageOutcome.Sent, port.declare(home))
        for (id in listOf("hh", "mm", "date", "batt")) assertEquals(PageOutcome.Sent, port.setImage(id, tile(id)))
        assertEquals(PageOutcome.Sent, port.setText("card", shown))
        Thread.sleep(WAIT_MS)
        rig.settle()
        val asked = synchronized(gateCommands) { gateCommands.drop(gatedBefore).map { it.second } }
        val lines = decisions().drop(decisionsBefore)
        assertEquals(asked.size, lines.size, "one decision line per frame built: $lines")
        assertTrue(lines.all { it.startsWith("ALLOW ") }, "$lines")
        assertEquals(lines.size, rig.frames().size - framesBefore, "a written frame without its decision line")
        assertTrue(asked.any { it == 0 || it == 7 }, "no page build in $asked")
        assertTrue(asked.count { it == IMAGE_DATA } >= TILES, "tile uploads missing in $asked")
        assertTrue(asked.contains(TEXT_UPDATE), "no text update in $asked")
        assertFalse(port.rebuildPending, "the create frame passed the gate, the page is up")
    }

    @Test
    fun `what the dashboard shows never reaches the log`() {
        val port = G2GlassesPort(glasses, CoroutineScope(Dispatchers.Unconfined))
        glasses.connect()
        port.declare(home)
        port.setText("card", shown)
        Thread.sleep(WAIT_MS)
        rig.settle()
        assertTrue(TestHooks.logLines.isNotEmpty())
        assertTrue(TestHooks.logLines.none { shown in it || "SECRET" in it }, "${TestHooks.logLines}")
        val leaked = TestHooks.logLines + "text: $shown"
        assertTrue(leaked.any { shown in it }, "control: the check must see a planted line")
    }

    private companion object {
        const val HUB = 0xE0
        const val IMAGE_DATA = 3
        const val TEXT_UPDATE = 5
        const val TILES = 4
        const val WAIT_MS = 3_000L
    }
}

/** Completes the driver's pending image ACK (a `CompletableDeferred<Boolean>`) with success. */
private fun ackSuccess(ack: CompletableDeferred<*>) {
    CompletableDeferred::class.java.getMethod("complete", Any::class.java).invoke(ack, true)
}
