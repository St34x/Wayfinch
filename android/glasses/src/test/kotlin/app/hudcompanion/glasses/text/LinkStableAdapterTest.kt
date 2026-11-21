// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.g2driver.LinkHooks
import app.hudcompanion.glasses.gate.ScreenRelease
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The operator's APK 5336 log of 2026-11-17: a page of ours was rebuilt 33 min after an arm drop, on the next
 * dashboard-close edge, and the log said "Disabled Hey Even wakeword" for a frame the gate denied. Base F5: the vendor
 * dashboard owns the screen when idle; a page of ours dies with its link; the log says what really went out.
 */
class LinkStableAdapterTest {
    private lateinit var text: G2GlassesText

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun listener() = checkNotNull(DriverHooks.listener)

    private fun linkUp() {
        text.connect()
        listener().authDone()
    }

    private fun gate(
        service: Int,
        command: Int,
    ) = DriverHooks.gate.allow(service, byteArrayOf(0x08, command.toByte()))

    @Test
    fun `an answer's page dies with an arm drop and the reconnected link holds every page frame on the phone`() {
        linkUp()
        text.showText("an answer")
        assertTrue(gate(HUB, CREATE), "control: an answer takes the screen")
        assertFalse(LinkHooks.pageHeld, "control: the driver may beat for our page")
        listener().log("G2: Disconnected RIGHT") // one arm drops, the adapter object stays
        assertTrue(text.screen.isReleased, "the screen is the firmware's again at the drop")
        assertTrue(LinkHooks.pageHeld, "no page heartbeat is built for a page that is gone")
        text.connect()
        listener().authDone()
        assertEquals(GlassesTextState.CONNECTED, text.state.value)
        assertFalse(gate(HUB, CREATE), "a later dashboard-close recovery cannot bring the old page back")
        assertFalse(gate(HUB, HEARTBEAT))
        assertTrue(gate(HUB, SHUTDOWN), "the page shutdown still passes")
    }

    @Test
    fun `a new auth sequence on the same adapter gives the screen back, even with no drop line`() {
        linkUp()
        text.showText("an answer")
        listener().log(G2GlassesText.READY) // a new auth sequence on the same adapter: a new link
        assertTrue(text.screen.isReleased)
        assertFalse(gate(HUB, CREATE))
    }

    @Test
    fun `the latch writes the driver's page-held flag at build, take and release`() {
        LinkHooks.pageHeld = false
        val latch = ScreenRelease()
        assertTrue(LinkHooks.pageHeld, "a new latch starts released")
        latch.take()
        assertFalse(LinkHooks.pageHeld)
        latch.release()
        assertTrue(LinkHooks.pageHeld)
    }

    @Test
    fun `the Hey Even off line is replaced by what happened when the gate held its frame`() {
        linkUp()
        assertFalse(gate(AI, CONFIG), "control: the gate denies the switch-off by name")
        listener().log(ForwardingHooks.WAKE_WORD_OFF)
        assertTrue(ForwardingHooks.WAKE_WORD_HELD in TestHooks.logLines, TestHooks.logLines.toString())
        assertFalse(ForwardingHooks.WAKE_WORD_OFF in TestHooks.logLines, "the log claimed a switch-off")
        listener().log("G2: Sent full Even-compatible init sequence")
        assertEquals("G2: Sent full Even-compatible init sequence", TestHooks.logLines.last(), "other lines unchanged")
    }

    @Test
    fun `the driver still logs the Hey Even line this adapter replaces, right after the frame`() {
        val g2 = File("../third_party/g2-driver/src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readText()
        val after = g2.substringAfter("sendEvenAICommand(heyEvenOff)").substringBefore("\n\n")
        assertTrue("Bridge.log(\"${ForwardingHooks.WAKE_WORD_OFF}\")" in after, after)
    }

    private companion object {
        private const val HUB = 0xE0
        private const val AI = 0x07
        private const val CREATE = 0
        private const val SHUTDOWN = 9
        private const val CONFIG = 10
        private const val HEARTBEAT = 12
    }
}
