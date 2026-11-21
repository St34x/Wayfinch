// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.FakeTextDriver
import app.hudcompanion.glasses.text.G2GlassesText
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

/** T1.441: [G2GlassesPort.releaseScreen] gives the screen to the firmware dashboard over the real gate. */
class ScreenReleasePortTest {
    private lateinit var driver: FakeTextDriver
    private lateinit var text: G2GlassesText
    private lateinit var port: G2GlassesPort

    @BeforeEach
    fun build() {
        TestHooks.reset()
        text =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) {
                FakeTextDriver().also { driver = it }
            }
        port = G2GlassesPort(text, CoroutineScope(Dispatchers.Unconfined))
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun linkUp() {
        text.connect()
        checkNotNull(DriverHooks.listener).authDone() // T1.450: CONNECTED only after both arms' auth answers
    }

    private fun gate(command: Int) = DriverHooks.gate.allow(HUB, byteArrayOf(0x08, command.toByte()))

    @Test
    fun `without a link the release is refused and nothing is closed`() {
        assertEquals(PageOutcome.Refused(Refusal.LINK_DOWN), port.releaseScreen())
        assertEquals(0, driver.pageDriver.closes)
        assertFalse(gate(HEARTBEAT), "the screen stays the firmware's")
    }

    @Test
    fun `a link with no page of ours sends no page create and no page heartbeat and closes nothing`() {
        linkUp()
        assertFalse(gate(HEARTBEAT), "T1.451: no page heartbeat at idle")
        assertFalse(gate(CREATE), "T1.451: the driver's own page recovery stays on the phone")
        assertFalse(gate(REBUILD))
        assertTrue(text.screen.isReleased)
        assertEquals(0, driver.pageDriver.closes)
        assertNull(port.picture.value)
    }

    @Test
    fun `a release closes our page and holds the heartbeat and creates until our next declare`() {
        linkUp()
        assertEquals(PageOutcome.Sent, port.declare(home))
        assertEquals(PageOutcome.Sent, port.releaseScreen())
        assertEquals(1, driver.pageDriver.closes)
        assertNull(port.picture.value)
        assertFalse(gate(HEARTBEAT), "the hub heartbeat stops: the firmware takes the screen")
        assertFalse(gate(CREATE), "the driver's own page recovery stays on the phone")
        assertTrue(gate(SHUTDOWN))
        assertEquals(PageOutcome.Sent, port.declare(home), "an approval page takes the screen again")
        assertTrue(gate(HEARTBEAT))
        assertTrue(gate(CREATE))
    }

    @Test
    fun `an answer on the text path takes the screen back`() {
        linkUp()
        port.releaseScreen()
        text.showText("x")
        assertTrue(gate(HEARTBEAT))
    }

    private companion object {
        const val HUB = 0xE0
        const val CREATE = 0
        const val REBUILD = 7
        const val SHUTDOWN = 9
        const val HEARTBEAT = 12
    }
}
