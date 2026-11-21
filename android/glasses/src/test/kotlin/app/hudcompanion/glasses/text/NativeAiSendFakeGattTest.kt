// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.gate.NativeAiFrames
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The `0x07` send on the real driver over a fake GATT, behind the gate `G2GlassesText` installs (T1.443): an ASK from
 * `NativeAiLink.send` reaches the GATT as service `0x07` command 3; CONFIG and SKILL build no packet, whether they
 * come through `send` or are forced straight into the driver's own Even AI path (the installed gate is the last word).
 */
class NativeAiSendFakeGattTest {
    private lateinit var rig: DriverRig

    @BeforeEach
    fun clean() = TestHooks.reset()

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun connected(): G2GlassesText {
        val glasses =
            G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links(MemoryPins())) {
                RigDriver(DriverRig().also { rig = it })
            }
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
        return glasses
    }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private val config = bytes(0x08, 0x0A, 0x10, 0x11, 0x6A, 0x02, 0x10, 0x20) // G2.kt setHeyEven(false)
    private val skill = bytes(0x08, 0x06, 0x10, 0x11, 0x42, 0x04, 0x08, 0x01, 0x10, 0x03)

    @Test
    fun `Given an ASK frame, When send runs, Then 0x07 command 3 is on the GATT and the gate line says ALLOW`() {
        val glasses = connected()
        val ask = NativeAiFrames.ask(1, "private question words")
        assertFalse(0x07 to 3 in rig.frames(), "control: no ASK frame before the send")
        assertTrue(glasses.nativeAi.send(ask))
        rig.settle()
        assertTrue(0x07 to 3 in rig.frames(), "the ASK did not reach the GATT: ${rig.frames()}")
        assertTrue("ALLOW svc=0x07 cmd=3 bytes=${ask.size}" in TestHooks.logLines, "${TestHooks.logLines}")
        assertTrue(TestHooks.logLines.none { "private" in it }, "his words are in a log line")
        glasses.release()
    }

    @Test
    fun `Given CONFIG or SKILL, Then send is false and no 0x07 frame reaches the GATT`() {
        val glasses = connected()
        assertFalse(glasses.nativeAi.send(config))
        assertFalse(glasses.nativeAi.send(skill))
        rig.settle()
        assertEquals(emptyList<Pair<Int, Int>>(), rig.frames().filter { it.first == 0x07 })
        assertTrue("DENY svc=0x07 cmd=10 bytes=${config.size}" in TestHooks.logLines, "${TestHooks.logLines}")
        glasses.release()
    }

    @Test
    fun `Given CONFIG forced into the driver's own Even AI path, Then the installed gate still builds no packet`() {
        val glasses = connected()
        rig.settle()
        val denied = { TestHooks.logLines.count { it.startsWith("DENY svc=0x07") } }
        val before = denied() // the driver's own Hey-Even-off frame at connect is one of them
        val writer = RigDriver(rig).nativeAiWriter
        writer.write(config)
        writer.write(skill)
        rig.settle()
        assertEquals(
            emptyList<Pair<Int, Int>>(),
            rig.frames().filter { it.first == 0x07 },
            "the installed gate let a denied 0x07 frame onto the GATT",
        )
        assertEquals(before + 2, denied(), "${TestHooks.logLines}")
        writer.write(NativeAiFrames.enter(1))
        rig.settle()
        assertTrue(0x07 to 1 in rig.frames(), "control: an allowed frame goes through the same writer")
        glasses.release()
    }
}
