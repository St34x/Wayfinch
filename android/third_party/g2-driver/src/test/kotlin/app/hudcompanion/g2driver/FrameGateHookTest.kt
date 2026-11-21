// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import android.content.Context
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationTargetException
import java.util.Locale

/** The hook in the vendored `buildPackets` (private class, reached by reflection): a denied frame yields no packet. */
class FrameGateHookTest {
    private val defaultGate = initialGate
    private val defaultLocale = Locale.getDefault()
    private val logLines = mutableListOf<String>()

    @AfterEach
    fun reset() {
        DriverHooks.gate = defaultGate
        DriverHooks.listener = null
        Locale.setDefault(defaultLocale)
    }

    private fun buildPackets(
        serviceId: Int,
        payload: ByteArray,
    ): List<*> {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.G2SendManager")
        val manager = cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val method =
            cls.getDeclaredMethod("buildPackets", java.lang.Byte.TYPE, ByteArray::class.java, java.lang.Boolean.TYPE)
        method.isAccessible = true
        return method.invoke(manager, serviceId.toByte(), payload, false) as List<*>
    }

    private fun listen() {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")

                override fun log(message: String) {
                    logLines += message
                }
            }
    }

    private val hubText = byteArrayOf(0x08, 0x05, 0x12, 0x02, 0x41, 0x42)

    @Test
    fun `no gate installed - an allowed-looking text frame builds no packet`() {
        assertFalse(defaultGate.allow(0xE0, hubText))
        listen()
        assertTrue(buildPackets(0xE0, hubText).isEmpty())
        assertEquals(listOf("G2: gate dropped frame svc=0xE0 bytes=${hubText.size}"), logLines)
    }

    @Test
    fun `a gate denying one service builds nothing for it and packets for another`() {
        val seen = mutableListOf<Int>()
        DriverHooks.gate =
            DriverHooks.FrameGate { id, _ ->
                seen += id
                id != 0x01
            }
        listen()
        assertTrue(buildPackets(0x01, byteArrayOf(0x08, 0x01, 0x12, 0x00)).isEmpty())
        val packets = buildPackets(0xE0, hubText)
        assertEquals(1, packets.size)
        val first = packets.single() as ByteArray
        assertEquals(0xAA, first[0].toInt() and 0xFF)
        assertEquals(0xE0, first[6].toInt() and 0xFF) // service id byte of the frame header
        assertEquals(listOf(0x01, 0xE0), seen) // unsigned ids, one gate call per frame
        assertEquals(1, logLines.size) // no log line for an allowed frame
    }

    @Test
    fun `a gate that throws an Exception denies`() {
        DriverHooks.gate = DriverHooks.FrameGate { _, _ -> throw IllegalStateException("boom") }
        assertTrue(buildPackets(0xE0, hubText).isEmpty())
    }

    @Test
    fun `a gate that throws an Error other than a VM error denies and logs the drop`() {
        listen()
        for (failure in listOf<() -> Throwable>({ NotImplementedError() }, { AssertionError("boom") })) {
            DriverHooks.gate = DriverHooks.FrameGate { _, _ -> throw failure() }
            assertTrue(buildPackets(0xE0, hubText).isEmpty())
        }
        assertEquals(List(2) { "G2: gate dropped frame svc=0xE0 bytes=${hubText.size}" }, logLines)
    }

    @Test
    fun `a VM error from the gate is not swallowed`() {
        DriverHooks.gate = DriverHooks.FrameGate { _, _ -> throw OutOfMemoryError("boom") }
        val thrown = assertThrows(InvocationTargetException::class.java) { buildPackets(0xE0, hubText) }
        assertTrue(thrown.cause is OutOfMemoryError)
    }

    @Test
    fun `the dropped-frame line uses ASCII digits whatever the default locale`() {
        Locale.setDefault(Locale.forLanguageTag("ar-u-nu-arab"))
        listen()
        assertTrue(buildPackets(0xE0, hubText).isEmpty())
        assertEquals(listOf("G2: gate dropped frame svc=0xE0 bytes=${hubText.size}"), logLines)
        assertTrue(Regex("^G2: gate dropped frame svc=0x[0-9A-F]{2} bytes=[0-9]+$").matches(logLines.single()))
    }

    @Test
    fun `the dropped-frame line holds service and size only, never a payload byte`() {
        listen()
        val text = "Hello glasses"
        val marker = ByteArray(16) { (0xA0 + it).toByte() }
        val address = listOf("C4", "11", "22", "33", "44", "55").joinToString(":")
        val payload = byteArrayOf(0x08, 0x05) + text.toByteArray() + marker + address.toByteArray()
        assertTrue(buildPackets(0xE0, payload).isEmpty())
        val line = logLines.single()
        assertEquals("G2: gate dropped frame svc=0xE0 bytes=${payload.size}", line)
        assertFalse(line.contains(text) || line.contains(address))
    }

    @Test
    fun `a listener whose log throws does not end buildPackets - the frame is still denied, a VM error goes on`() {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")

                override fun log(message: String) = error("sink closed")
            }
        assertTrue(buildPackets(0xE0, hubText).isEmpty())
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")

                override fun log(message: String) = throw StackOverflowError()
            }
        val thrown = assertThrows(InvocationTargetException::class.java) { buildPackets(0xE0, hubText) }
        assertTrue(thrown.cause is StackOverflowError)
    }

    companion object {
        /** Captured before any test installs a gate: the fail-closed default of a fresh JVM. */
        private val initialGate: DriverHooks.FrameGate = DriverHooks.gate
    }
}
