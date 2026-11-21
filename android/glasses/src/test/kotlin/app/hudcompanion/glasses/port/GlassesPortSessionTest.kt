// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.RigDriver
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A whole dashboard session as the app will run it, over the real driver and a fake GATT (display scope on one
 * thread): declare, tiles, texts, a relayout, typed driver events, the answer path taking the page, a second
 * declare, release. Checks what a user's phone could not see go wrong: a frame without a gate decision line, a
 * planted text, address or serial in the log, a write after release.
 */
class GlassesPortSessionTest {
    private val display = Executors.newSingleThreadExecutor { Thread(it, "display-session-test") }
    private val decisionShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")
    private val unique = System.nanoTime().toString()
    private val dashboardText = "Dinner at eight SECRET-$unique"
    private val answerText = "The answer is forty-two SECRET-$unique"
    private val plantedAddress = "5A:" + unique.takeLast(10).chunked(2).joinToString(":") { it.padStart(2, '0') }
    private val plantedSerial = "SN$unique"
    private val seen = CopyOnWriteArrayList<GlassesEvent>()
    private lateinit var rig: DriverRig
    private lateinit var glasses: G2GlassesText
    private lateinit var port: G2GlassesPort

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
                if (service == HUB && FieldOne.command(payload) == IMAGE_DATA) {
                    (rig.getField("pendingImgAck") as? CompletableDeferred<*>)?.let(::completeAck)
                }
                adapterGate.allow(service, payload)
            }
        port = G2GlassesPort(glasses, CoroutineScope(Dispatchers.Unconfined))
        CoroutineScope(Dispatchers.Unconfined).launch { port.events.collect { seen += it } }
    }

    @AfterEach
    fun tearDown() {
        rig.g2.disconnect()
        display.shutdownNow()
        TestHooks.reset()
    }

    private fun tile(id: String): PageImage {
        val box = home.images.first { it.id == id }.rect
        return PageImage(box.width, box.height, BooleanArray(box.width * box.height) { (it + id.length) % 3 == 0 })
    }

    private fun decisions() = TestHooks.logLines.filter { decisionShape.matches(it) }

    private fun settle() {
        Thread.sleep(WAIT_MS)
        rig.settle()
    }

    @Test
    fun `a dashboard session writes only gated frames, leaks nothing to the log and writes nothing after release`() {
        val before = rig.packets().size
        assertEquals(0, before, "a frame was written before the link was up")
        glasses.connect()
        rig.settle()
        val framesAtStart = rig.frames().size
        val decisionsAtStart = decisions().size
        val listener = checkNotNull(DriverHooks.listener)

        assertEquals(PageOutcome.Sent, port.declare(home))
        for (id in listOf("hh", "mm", "date", "batt")) assertEquals(PageOutcome.Sent, port.setImage(id, tile(id)))
        assertEquals(PageOutcome.Sent, port.setText("card", dashboardText))
        assertEquals(PageOutcome.Sent, port.setText("dots", "..."))
        settle()
        assertEquals(PageOutcome.Sent, port.relayout(home.copy(texts = home.texts.drop(1))))
        assertEquals(PageOutcome.Refused(Refusal.UNKNOWN_ID), port.setText("dots", "gone"))

        listener.battery(80, true)
        listener.touch("G2", "single_tap", 0L, 2)
        listener.touch("G2", "swipe_up", 0L, null)
        listener.log("G2: Found glasses: $plantedAddress serial=$plantedSerial")

        glasses.showText(answerText) // the answer path takes the page
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "again"))
        settle()

        val firstLinkEvents = seen.toList()
        assertEquals(
            listOf(
                GlassesEvent.LinkUp,
                GlassesEvent.Battery(80, true, "g2"),
                GlassesEvent.Gesture(GestureKind.TAP, 2),
                GlassesEvent.Gesture(GestureKind.SWIPE_UP, null),
                GlassesEvent.PageLost,
            ),
            firstLinkEvents,
        )

        val lines = decisions().drop(decisionsAtStart)
        val written = rig.frames().size - framesAtStart
        assertEquals(lines.size, written, "a written frame without its decision line, or a line without a frame")
        assertTrue(lines.none { it.startsWith("DENY") }, "the dashboard session was denied a frame: $lines")
        val log = TestHooks.logLines
        assertTrue(log.none { "SECRET" in it || unique in it }, "planted text or serial in the log: $log")
        assertTrue(log.none { plantedAddress in it || plantedSerial in it }, "planted address/serial in the log")
        assertTrue(log.any { it.startsWith("G2: Found glasses") }, "control: the planted driver line must be logged")

        port.release()
        rig.settle()
        val packets = rig.packets().size
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.declare(home))
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.setText("card", "late"))
        glasses.showText("late answer")
        listener.battery(10, false)
        settle()
        assertEquals(packets, rig.packets().size, "a packet was written after release")
        assertTrue(DriverHooks.linkClosed)
    }

    private companion object {
        const val HUB = 0xE0
        const val IMAGE_DATA = 3
        const val WAIT_MS = 3_000L
    }
}

/** Completes the driver's pending image ACK (a `CompletableDeferred<Boolean>`) with success. */
private fun completeAck(ack: CompletableDeferred<*>) {
    CompletableDeferred::class.java.getMethod("complete", Any::class.java).invoke(ack, true)
}
