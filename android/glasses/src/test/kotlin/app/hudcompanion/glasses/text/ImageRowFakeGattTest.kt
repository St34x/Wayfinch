// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.sgcs.G2
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The image and mic rows on the real driver over a fake GATT, behind the gate `G2GlassesText` installs: an image
 * upload reaches the GATT whole, so do the driver's own mic on and mic off, any other audio-control payload sent the
 * same way builds no packet, and the decision lines hold neither the pixels nor anything but service, command and size.
 */
class ImageRowFakeGattTest {
    private val decisionShape = Regex("^(ALLOW|DENY) svc=0x[0-9A-F]{2} cmd=-?[0-9]+ bytes=[0-9]+$")
    private lateinit var rig: DriverRig

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun hub(
        method: String,
        vararg args: Any?,
    ): ByteArray {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.EvenHubProto")
        val instance = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val target = cls.declaredMethods.single { it.name == method }.apply { isAccessible = true }
        return target.invoke(instance, *args) as ByteArray
    }

    /** The driver's own hub send path (`sendEvenHubCommand`): the gate, then the packets to the GATT. */
    private fun send(payload: ByteArray) {
        val method = G2::class.java.getDeclaredMethod("sendEvenHubCommand", ByteArray::class.java)
        method.isAccessible = true
        method.invoke(rig.g2, payload)
        rig.settle()
    }

    private fun connected(): G2GlassesText {
        val glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(MemoryPins())) {
                RigDriver(DriverRig().also { rig = it })
            }
        glasses.connect()
        glasses.screen.take() // T1.451: the raw hub sends below stand for a page of ours, which takes the screen
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        return glasses
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    @Test
    fun `an image upload and the driver mic on and off pass the installed gate, any other audio control does not`() {
        val glasses = connected()
        assertFalse(0xE0 to 3 in rig.frames(), "control: no image frame before the upload")
        val marker = ByteArray(16) { (0xC3 xor (it * 29)).toByte() }
        val data = ByteArray(4096) { (it * 11).toByte() }.also { marker.copyInto(it, 0) }
        val upload = hub("updateImageRawDataMessage", 20, "tile0", 7, 4096, 0, 0, 4096, data)
        send(upload)
        assertTrue(0xE0 to 3 in rig.frames(), "the image fragment did not reach the GATT: ${rig.frames()}")
        val written = rig.packets().map { it.toList() }
        assertTrue(written.any { it.windowed(marker.size).contains(marker.toList()) }, "the pixels are not on the GATT")
        val on = hub("audioControlMessage", true, 0)
        val wider = on.copyOf().also { it[it.size - 1] = 2 } // field 18 = 08 02: no mic state the gate knows
        val packets = rig.packets().size
        send(wider)
        send(byteArrayOf(0x08, 0x0F)) // the command alone
        assertFalse(0xE0 to 15 in rig.frames(), "an audio-control frame other than on/off reached the GATT")
        assertEquals(packets, rig.packets().size, "an audio-control frame other than on/off wrote bytes")
        send(on)
        send(hub("audioControlMessage", false, 0))
        val micFrames = rig.frames().count { it == 0xE0 to 15 }
        assertTrue(micFrames >= 2, "mic on and off did not reach the GATT: ${rig.frames()}")
        val decisions = TestHooks.logLines.filter { it.startsWith("ALLOW ") || it.startsWith("DENY ") }
        assertTrue("ALLOW svc=0xE0 cmd=3 bytes=${upload.size}" in decisions, "$decisions")
        assertEquals(2, decisions.count { it.startsWith("DENY svc=0xE0 cmd=15 ") }, "$decisions")
        assertEquals(2, decisions.count { it.startsWith("ALLOW svc=0xE0 cmd=15 bytes=${on.size}") }, "$decisions")
        assertTrue(decisions.all { decisionShape.matches(it) }, "$decisions")
        for (line in TestHooks.logLines) assertFalse(hex(marker) in line.uppercase(), line)
        glasses.release()
    }
}
