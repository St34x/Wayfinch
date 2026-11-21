// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DeviceStore
import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.pin.ArmPair
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * SAT-PL-G7 (b) through the real driver with a pin stored: addresses that come from the driver's own stores (its
 * address store, which `connectByAddress` reads, and `DeviceStore`) open no client and write nothing; the pinned
 * pair through the same path does reach `connectGatt` (the control).
 */
class PinnedStoreDriverTest {
    private val pin = ArmPair(address(0x11), address(0x12))
    private val planted = ArmPair(address(0x21), address(0x22))
    private val armName = "Glasses G2_L_" + System.nanoTime()
    private val context = PrefsContext()
    private lateinit var rig: DriverRig
    private lateinit var glasses: G2GlassesText

    /** An address built at run time (no literal address in the test source). */
    private fun address(last: Int) = List(6) { if (it == 5) last.toString(16).uppercase() else OCTET }.joinToString(":")

    @BeforeEach
    fun connectPinned() {
        TestHooks.reset()
        glasses =
            G2GlassesText(context, TestHooks.direct, TestHooks.links(MemoryPins(pin))) {
                RigDriver(DriverRig().also { rig = it })
            }
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        rig.settle()
    }

    @AfterEach
    fun restore() {
        glasses.release()
        DeviceStore.apply("glasses", "fullyBooted", false)
        DeviceStore.apply("glasses", "controllerMacAddress", "")
        TestHooks.reset()
    }

    /** Runs [step]; true when it reached a connectGatt overload. */
    private fun opens(step: () -> Unit): Boolean {
        DriverHooks.connectApiUsed = null
        step()
        return DriverHooks.connectApiUsed != null
    }

    private fun refusals() = TestHooks.logLines.count { it == FakeTextDriver.PIN_REFUSAL }

    @Test
    fun `connectByAddress - an unpinned pair planted in the driver's address store opens nothing`() {
        rig.adapterOf(armName)
        rig.setField("leftGatt", null) // T1.450: no live arm, so connectByAddress opens both (a live arm is kept)
        rig.setField("rightGatt", null)
        context.plant("planted", planted.left, planted.right)
        val written = rig.packets().size
        assertFalse(opens { rig.g2.connectById("planted") }, "a planted address opened a client")
        rig.settle()
        assertEquals(2, refusals(), "both planted arms reach the shim's address check")
        assertEquals(written, rig.packets().size)
        context.plant("control", pin.left, pin.right)
        assertTrue(opens { rig.g2.connectById("control") }, "control: the pinned pair did not reach connectGatt")
        assertEquals(2, refusals())
    }

    /** `connectController` reads the ring's address from `DeviceStore` and asks the glasses to connect to it. */
    @Test
    fun `a planted DeviceStore address opens nothing and writes nothing`() {
        DeviceStore.apply("glasses", "fullyBooted", true)
        DeviceStore.apply("glasses", "controllerMacAddress", planted.left)
        val written = rig.packets().size
        assertFalse(opens { rig.g2.connectController() }, "a DeviceStore address opened a client")
        rig.settle()
        assertEquals(written, rig.packets().size, "the ring connect frame reached the GATT")
        assertTrue(TestHooks.logLines.any { it.startsWith("DENY svc=0x80 cmd=6 ") }, "the driver did not try the frame")
        val ring = "G2: Sent RING_CONNECT_INFO for MAC <address>"
        assertTrue(ring in TestHooks.logLines, "the ring line of the driver is not masked whole")
        val octet = Regex("""(?<![0-9A-Za-z])$OCTET(?![0-9A-Za-z])""")
        val leaked = TestHooks.logLines.filter { octet.containsMatchIn(it) }
        assertEquals(emptyList<String>(), leaked, "an octet of the address reached the log port")
    }

    private companion object {
        const val OCTET = "5A"
    }
}
