// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import android.content.Context
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The typed sys-event seam (hunk H5, T1.364): `Bridge.sendSysEvent` and its one call site in the vendored driver. */
class SysEventSeamTest {
    private val calls = mutableListOf<Triple<Int, Int?, Long>>()

    @AfterEach
    fun reset() {
        DriverHooks.listener = null
    }

    private fun listen() {
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")

                override fun sysEvent(
                    type: Int,
                    source: Int?,
                    timestamp: Long,
                ) {
                    calls += Triple(type, source, timestamp)
                }
            }
    }

    @Test
    fun `sendSysEvent forwards the raw values and drops a null type`() {
        listen()
        Bridge.sendSysEvent(9, 2, 7L)
        Bridge.sendSysEvent(10, null, 8L)
        Bridge.sendSysEvent(null, 1, 9L)
        assertEquals(listOf(Triple(9, 2, 7L), Triple(10, null, 8L)), calls)
    }

    @Test
    fun `with no listener or the default body a sys event is dropped`() {
        Bridge.sendSysEvent(9, 2, 0L)
        DriverHooks.listener =
            object : DriverHooks.Listener {
                override val context: Context get() = error("no context in this test")
            }
        Bridge.sendSysEvent(9, 2, 0L)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `the driver calls the seam once, in the unknown-event branch reached only after the debounce`() {
        val lines = File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readLines()
        val seam = lines.indices.filter { "sendSysEvent" in lines[it] }
        assertEquals(listOf(SEAM_LINE - 1), seam)
        assertTrue(lines[SEAM_LINE - 1].trim().startsWith("Bridge.log(\"G2: unknown event type: \$sysFields\");"))
        val handler = lines.indices.filter { "handleTouchEvent(" in lines[it] }
        assertEquals(2, handler.size, "one declaration, one call")
        val debounce = lines.indices.single { lines[it].trim() == "lastClickTimestamp = timestamp" }
        assertEquals(debounce + 1, handler.first(), "the only call follows the 250 ms debounce")
        assertTrue(handler.last() < seam.single() && lines[handler.last()].contains("private fun handleTouchEvent"))
    }

    private companion object {
        const val SEAM_LINE = 5038
    }
}
