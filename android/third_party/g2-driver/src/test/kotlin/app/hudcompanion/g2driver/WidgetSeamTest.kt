// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The dashboard-widget seam (hunks W1 and W2, T1.457): the shim, its two call sites and what they replaced. */
class WidgetSeamTest {
    private val seen = mutableListOf<String>()
    private val lines =
        File(G2Structure.moduleDir, "src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt").readLines()

    @AfterEach
    fun reset() {
        WidgetHooks.sink = null
        WidgetHooks.layout = null
    }

    @Test
    fun `inbound 0x1F goes to the layout sink only, every other service to the widget sink only`() {
        WidgetHooks.sink = WidgetHooks.Sink { svc, _, _ -> seen += "widget $svc" }
        WidgetHooks.layout = WidgetHooks.Sink { svc, payload, left -> seen += "layout $svc ${payload.toList()} $left" }
        WidgetHooks.inbound(0x1F, byteArrayOf(8, 1), "L")
        WidgetHooks.inbound(0x01, byteArrayOf(8, 3), "R")
        WidgetHooks.inbound(0x0C, byteArrayOf(8, 2), "R")
        assertEquals(listOf("layout 31 [8, 1] true", "widget 1", "widget 12"), seen)
        WidgetHooks.layout = null
        WidgetHooks.inbound(0x1F, byteArrayOf(8, 1), "L")
        assertEquals(3, seen.size, "with no layout sink a 0x1F frame is dropped, never given to the widget sink")
    }

    @Test
    fun `inbound hands the unsigned service id, the raw payload and the arm to the sink`() {
        WidgetHooks.sink = WidgetHooks.Sink { svc, payload, left -> seen += "$svc ${payload.toList()} $left" }
        WidgetHooks.inbound(0x0C, byteArrayOf(8, 2), "L")
        WidgetHooks.inbound(0x01, byteArrayOf(8, 3), "R")
        WidgetHooks.inbound(0xE0.toByte(), byteArrayOf(8), "R")
        assertEquals(listOf("12 [8, 2] true", "1 [8, 3] false", "224 [8] false"), seen)
    }

    @Test
    fun `with no sink the frame is dropped, a sink that throws loses only the frame`() {
        WidgetHooks.inbound(0x01, byteArrayOf(8, 3), "R")
        WidgetHooks.sink = WidgetHooks.Sink { _, _, _ -> error("boom") }
        WidgetHooks.inbound(0x01, byteArrayOf(8, 3), "R")
        WidgetHooks.sink = WidgetHooks.Sink { _, _, _ -> throw OutOfMemoryError() }
        assertThrows(OutOfMemoryError::class.java) { WidgetHooks.inbound(0x01, byteArrayOf(8, 3), "R") }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `attach keeps one seam per owner, a copy of the heartbeat, the magic and the arm of each send`() {
        val owner = Any()
        assertNull(WidgetHooks.seam(owner))
        val heartbeat = byteArrayOf(8, 12)
        var magic = 41
        WidgetHooks.attach(owner, heartbeat, { ++magic }) { svc, payload, left -> seen += "$svc ${payload.size} $left" }
        heartbeat[0] = 0
        val seam = checkNotNull(WidgetHooks.seam(owner))
        assertEquals(listOf<Byte>(8, 12), seam.heartbeat.toList())
        seam.heartbeat[1] = 0
        assertEquals(listOf<Byte>(8, 12), seam.heartbeat.toList(), "a reader cannot change the heartbeat")
        assertEquals(42, seam.nextMagic())
        seam.write(0x01, ByteArray(17), left = false)
        seam.write(0x01, ByteArray(10), left = true)
        assertEquals(listOf("1 17 false", "1 10 true"), seen)
        assertNull(WidgetHooks.seam(Any()), "another owner has no seam")
        WidgetHooks.attach(owner, heartbeat, { 0 }) { _, _, _ -> }
        assertTrue(WidgetHooks.seam(owner) !== seam, "a second attach replaces the seam")
    }

    @Test
    fun `hunk W1 sends through buildPackets to one arm, hunk W2 replaces the dashboard handler call`() {
        val attach = lines.indices.filter { "WidgetHooks.attach(" in lines[it] }
        assertEquals(1, attach.size)
        val init = lines.indexOfFirst { it == "    init {" }
        assertEquals(init + 1, attach.single(), "the seam is not the first line of the G2 init block")
        val first = lines[attach.single()]
        assertTrue(first.endsWith("val packets = sendManager.buildPackets(" + BUILD_ARGS + ")"), first)
        assertEquals("        sendToGlasses(packets, left = left, right = !left) }; hasMic = true", lines[init + 2])
        val inbound = lines.indices.filter { "WidgetHooks.inbound(" in lines[it] }
        assertEquals(1, inbound.size)
        val routed =
            "ServiceID.DASHBOARD.value, 0x0C.toByte(), 0x1F.toByte() -> app.hudcompanion.g2driver.WidgetHooks.inbound("
        assertTrue(lines[inbound.single()].trim().startsWith(routed), lines[inbound.single()])
        assertEquals(1, lines.count { "handleDashboardResponse" in it }, "the driver's own handler is still called")
    }

    private companion object {
        const val BUILD_ARGS = "serviceId = serviceId.toByte(), payload = payload, reserveFlag = true"
    }
}
