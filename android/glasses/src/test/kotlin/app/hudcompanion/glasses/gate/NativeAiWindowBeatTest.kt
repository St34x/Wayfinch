// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.LinkHooks
import kotlinx.coroutines.flow.emptyFlow
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The 0xE0:12 heartbeat of the Even AI window (T1.461): the driver's builder makes `08 0C 10 m 72 02 08 00`
 * (open-g2-hub `glasses_session.dart:287-299`, Faceclaw `{1:12, 2:m, 14:{1:0}}`), our gate lets it pass with no page
 * (the row has no page condition; the timer sends it only while the window is open), and the native AI channel
 * switches the driver's window flag.
 */
class NativeAiWindowBeatTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** The vendored driver's private `EvenHubProto.evenHubMessage` (by reflection, as `DriverBuilderFramesTest`). */
    private fun windowBeat(magic: Int): ByteArray {
        val proto = Class.forName("app.hudcompanion.g2driver.sgcs.EvenHubProto")
        val instance = proto.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val cmd = checkNotNull(Class.forName("app.hudcompanion.g2driver.sgcs.EvenHubCmd").enumConstants)
        val heartbeat = cmd.single { "$it" == "HEARTBEAT" }
        val build = proto.declaredMethods.single { it.name == "evenHubMessage" }.apply { isAccessible = true }
        return build.invoke(instance, heartbeat, 14, bytes(0x08, 0x00), magic, null) as ByteArray
    }

    @Test
    fun `the window beat is 08 0C 10 m 72 02 08 00 and the gate passes it`() {
        for (magic in listOf(0, 1, 77, 127)) {
            val frame = windowBeat(magic)
            assertArrayEquals(bytes(0x08, 0x0C, 0x10, magic, 0x72, 0x02, 0x08, 0x00), frame)
            val decision = FrameGuard().decide(0xE0, frame)
            assertTrue(decision.allowed, decision.line)
            assertEquals("ALLOW svc=0xE0 cmd=12 bytes=8", decision.line)
        }
    }

    @Test
    fun `the native AI channel opens and closes the driver's window flag, with one line each`() {
        val lines = mutableListOf<String>()
        val old = LinkHooks.aiWindow
        try {
            val channel = NativeAiChannel(MicTap { true }, emptyFlow(), { null }, lines::add)
            channel.window(true)
            assertTrue(LinkHooks.aiWindow)
            channel.window(false)
            assertEquals(false, LinkHooks.aiWindow)
            assertEquals(listOf("nativeai: page_beat window=true", "nativeai: page_beat window=false"), lines)
        } finally {
            LinkHooks.aiWindow = old
        }
    }
}
