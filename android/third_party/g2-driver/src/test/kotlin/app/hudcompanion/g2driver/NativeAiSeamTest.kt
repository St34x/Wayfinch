// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The inbound `0x07` seam (hunk H6, T1.430a): `Bridge.sendEvenAi`, its one call site and the payload-free log line. */
class NativeAiSeamTest {
    private val seen = mutableListOf<List<Byte>>()

    @AfterEach
    fun reset() {
        DriverHooks.nativeAi = null
    }

    @Test
    fun `sendEvenAi hands the raw payload to the installed sink`() {
        DriverHooks.nativeAi = DriverHooks.NativeAiSink { seen += it.toList() }
        Bridge.sendEvenAi(byteArrayOf(8, 1))
        assertEquals(listOf(listOf<Byte>(8, 1)), seen)
    }

    @Test
    fun `with no sink the payload is dropped, a sink that throws loses only the frame`() {
        Bridge.sendEvenAi(byteArrayOf(8, 1))
        DriverHooks.nativeAi = DriverHooks.NativeAiSink { error("boom") }
        Bridge.sendEvenAi(byteArrayOf(8, 1))
        DriverHooks.nativeAi = DriverHooks.NativeAiSink { throw OutOfMemoryError() }
        assertThrows(OutOfMemoryError::class.java) { Bridge.sendEvenAi(byteArrayOf(8, 1)) }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `the driver raises the seam once, in the 0x07 handler, and that handler logs no payload hex`() {
        val lines = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readLines()
        val calls = lines.indices.filter { "sendEvenAi" in lines[it] }
        assertEquals(1, calls.size)
        val start = lines.indexOfFirst { it.contains("private fun handleEvenAIResponse(") }
        val end = lines.drop(start).indexOfFirst { it == "    }" } + start
        assertTrue(calls.single() in start..end, "the seam is outside handleEvenAIResponse")
        val body = lines.subList(start, end + 1).joinToString("\n")
        assertFalse("raw=" in body || "%02X" in body || "joinToString" in body, "the handler logs payload bytes")
    }
}
