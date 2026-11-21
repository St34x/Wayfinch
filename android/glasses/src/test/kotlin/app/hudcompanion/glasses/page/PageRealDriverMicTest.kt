// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import android.bluetooth.BluetoothGattCallback
import android.content.Context
import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.gate.FieldOne
import app.hudcompanion.glasses.text.DriverRig
import app.hudcompanion.glasses.text.TestHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The mic rule against the real driver and a fake GATT: the mic is switched on through the driver's own
 * `setMicEnabled`, then a relayout must put no page frame and no mic frame on the wire; once the mic is off the same
 * relayout rebuilds the page and still sends no mic-on frame.
 */
class PageRealDriverMicTest {
    private val hubCommands = CopyOnWriteArrayList<Int>()
    private val display = Executors.newSingleThreadExecutor { Thread(it, "display-qa") }
    private lateinit var rig: DriverRig

    @BeforeEach
    fun setUp() {
        TestHooks.reset()
        DeviceStore.apply("glasses", "micEnabled", false)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = TestHooks.context

                override fun owns(callback: BluetoothGattCallback): Boolean = true
            }
        DriverHooks.gate =
            DriverHooks.FrameGate { service, payload ->
                if (service == HUB) hubCommands += FieldOne.command(payload)
                true
            }
        rig = DriverRig()
        rig.setField("displayScope", CoroutineScope(display.asCoroutineDispatcher() + SupervisorJob()))
        rig.connect()
        rig.settle()
    }

    @AfterEach
    fun tearDown() {
        DeviceStore.apply("glasses", "micEnabled", false)
        rig.g2.disconnect()
        display.shutdownNow()
        TestHooks.reset()
    }

    private fun wire(block: () -> Unit): List<Int> {
        val before = hubCommands.size
        block()
        Thread.sleep(WAIT_MS)
        rig.settle()
        return hubCommands.drop(before).filter { it != HEARTBEAT }
    }

    private val first =
        PageLayout(listOf(TextBox("a", PageRect(0, 0, 376, 100)), TextBox("b", PageRect(0, 100, 376, 100))))
    private val second =
        PageLayout(listOf(TextBox("a", PageRect(0, 0, 376, 100)), TextBox("b", PageRect(0, 100, 376, 188))))

    @Test
    fun `a relayout while the driver's own mic flag is on puts nothing on the wire`() {
        val page = G2Page(G2PageDriver(rig.g2))
        wire { assertEquals(PageOutcome.Sent, page.declare(first)) }
        wire { rig.g2.setMicEnabled(true) }
        assertEquals(true, DeviceStore.get("glasses", "micEnabled"))
        val refused = wire { assertEquals(PageOutcome.Refused(Refusal.MIC_ON), page.relayout(second)) }
        assertEquals(emptyList<Int>(), refused, "frames after a refused relayout: $refused")
        assertEquals(first, page.layout)
        wire { rig.g2.setMicEnabled(false) }
        val audioBefore = hubCommands.count { it == AUDIO }
        val built = wire { assertEquals(PageOutcome.Sent, page.relayout(second)) }
        assertEquals(1, built.count { it in BUILD }, "$built")
        assertEquals(audioBefore, hubCommands.count { it == AUDIO }, "the rebuild sent a mic frame: $built")
    }

    private companion object {
        const val HUB = 0xE0
        const val HEARTBEAT = 12
        const val AUDIO = 15
        val BUILD = setOf(0, 7)
        const val WAIT_MS = 1_500L
    }
}
