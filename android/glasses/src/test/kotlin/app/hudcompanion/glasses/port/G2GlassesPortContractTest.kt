// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.FakeTextDriver
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.glasses.text.TestHooks
import app.hudcompanion.glasses.text.authDone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The contract against [G2GlassesPort] over a fake driver, and what only the real port does with the connection. */
class G2GlassesPortContractTest : GlassesPortContract() {
    private lateinit var driver: FakeTextDriver
    private lateinit var text: G2GlassesText
    override lateinit var port: G2GlassesPort

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text =
            G2GlassesText(
                TestHooks.context,
                TestHooks.direct,
                TestHooks.links(),
            ) { FakeTextDriver().also { driver = it } }
        port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun hooks() = checkNotNull(DriverHooks.listener)

    override fun linkUp() {
        text.connect()
        hooks().authDone()
    }

    override fun linkDown() = hooks().log("${G2GlassesText.DISCONNECTED}LEFT")

    override fun driverBattery(
        level: Int,
        charging: Boolean,
    ) = hooks().battery(level, charging)

    override fun driverTouch(
        gesture: String,
        source: Int?,
    ) = hooks().touch("G2", gesture, 0L, source)

    private fun frame(command: Int) = byteArrayOf(0x08, command.toByte())

    private fun gate(
        service: Int,
        command: Int,
    ) = DriverHooks.gate.allow(service, frame(command))

    @Test
    fun `a sent declare holds rebuildPending until the create frame has passed the gate`() {
        linkUp()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertTrue(port.rebuildPending)
        gate(0xE0, 5) // a text update
        gate(0xE0, 3) // an image fragment
        gate(0xE0, 9) // a shutdown
        gate(0x80, 7) // another service with the number 7
        assertTrue(port.rebuildPending, "only a hub create or rebuild frame is the evidence")
        gate(0xE0, 7)
        assertFalse(port.rebuildPending)
    }

    @Test
    fun `a create frame that passes the gate before the call returns settles at once`() {
        linkUp()
        driver.pageDriver.onFrame = { gate(0xE0, 0) } // an inline display scope: the frame is seen inside the call
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertFalse(port.rebuildPending)
    }

    @Test
    fun `a create frame with no page change in flight is no evidence, a refused call arms nothing`() {
        linkUp()
        gate(0xE0, 0)
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.relayout(home))
        gate(0xE0, 0)
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertTrue(port.rebuildPending, "the early frames must not count for the later declare")
    }

    @Test
    fun `a relayout sets rebuildPending again and the next create frame clears it`() {
        linkUp()
        port.declare(home)
        gate(0xE0, 0)
        val moved = home.copy(texts = home.texts.drop(1))
        assertEquals(PageOutcome.Sent, port.relayout(moved))
        assertTrue(port.rebuildPending)
        gate(0xE0, 7)
        assertFalse(port.rebuildPending)
    }

    @Test
    fun `the text path replaces the page, the port forgets it and says so`() {
        record()
        linkUp()
        text.showText("answer") // no page declared yet: nothing was lost
        port.declare(home)
        text.showText("answer")
        assertEquals(listOf(GlassesEvent.LinkUp, GlassesEvent.PageLost), seen.toList())
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "x"))
        assertEquals(PageOutcome.Sent, port.declare(home))
        text.clear()
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "x"))
        assertTrue(driver.names().containsAll(listOf("sendTextWall:answer", "clearDisplay")))
    }

    @Test
    fun `T1_417-AC-3 the text path and an ERROR state set the picture to null`() {
        linkUp()
        port.declare(home)
        port.setText("card", "milk")
        text.showText("answer")
        assertNull(port.picture.value, "PageLost")
        port.declare(home)
        assertTrue(port.picture.value != null)
        hooks().permissionMissing() // state ERROR
        assertEquals(GlassesTextState.ERROR, text.state.value)
        assertNull(port.picture.value)
    }

    @Test
    fun `a second auth that the state never showed still resets the page`() {
        linkUp()
        port.declare(home)
        hooks().authDone() // the link flapped between two calls: CONNECTED both times
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "x"))
        assertEquals(PageOutcome.Sent, port.declare(home))
    }

    @Test
    fun `after release the driver's events no longer reach the flow`() {
        record()
        linkUp()
        port.release()
        driverBattery(50, false)
        driverTouch("single_tap", 2)
        assertEquals(listOf(GlassesEvent.LinkUp, GlassesEvent.LinkDown), seen.toList())
    }
}
