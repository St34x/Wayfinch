// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The four widget rows of the gate (spec widget-v1 section 6) and everything else on `0x01` and `0x0C`, which stays
 * denied: the driver's own builders (reached by reflection), the frames the spec names, and every one-byte change of
 * the prelude. The allowed bytes are the hex of the spec, not the builder's output.
 */
class WidgetRowTest {
    private val guard = FrameGuard()

    private fun bytes(text: String): ByteArray =
        text
            .trim()
            .split(Regex("\\s+"))
            .map { it.toInt(16).toByte() }
            .toByteArray()

    private fun allowed(
        service: Int,
        payload: ByteArray,
    ): Boolean = guard.decide(service, payload).allowed

    private fun driver(
        owner: String,
        method: String,
        vararg args: Any?,
    ): ByteArray {
        val cls = Class.forName("app.hudcompanion.g2driver.sgcs.$owner")
        val instance = cls.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val target = cls.declaredMethods.single { it.name == method }
        target.isAccessible = true
        return target.invoke(instance, *args) as ByteArray
    }

    private val prelude = bytes("08 02 10 9C 01 22 0A 1A 08 12 06 12 04 08 00 10 00")
    private val settings = bytes("08 02 10 2A 22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 04 30 00 38 01")
    private val title = "57 61 79 66 69 6E 63 68 20 77 69 64 67 65 74 20 4F 4B"
    private val list = bytes("08 02 10 2A 22 25 08 01 10 01 1A 1F 08 01 10 00 18 00 20 00 2A 13 $title 00 38 02")

    @Test
    fun `the four rows of the spec pass the gate`() {
        assertTrue(allowed(0x01, prelude), "the prelude")
        assertTrue(allowed(0x01, settings), "the settings")
        assertTrue(allowed(0x01, bytes("08 04 10 2C 2A 04 08 01 10 00")), "the answer to a command 3")
        assertTrue(allowed(0x0C, list), "the list")
        assertEquals("ALLOW svc=0x01 cmd=2 bytes=17", guard.decide(0x01, prelude).line)
    }

    @Test
    fun `the settings and the list pass for every magic 0 to 255, both clocks and both units`() {
        for (magic in 0L..255L) {
            for (twelve in listOf(true, false)) {
                for (metric in listOf(true, false)) {
                    assertTrue(allowed(0x01, WidgetFrames.settings(magic, twelve, metric)), "magic $magic")
                }
            }
            assertTrue(allowed(0x0C, WidgetFrames.list(magic)), "list magic $magic")
        }
        assertFalse(allowed(0x01, WidgetFrames.settings(256, twelveHour = false, metric = true)), "magic 256")
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, 2, 1)), "halfDayFormat 2")
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, 0, 3)), "temperatureUnit 3")
    }

    @Test
    fun `the answer row takes any magic and package id, only fields 1, 2 and 5 with a flag 0`() {
        for (magic in listOf(0L, 0x2CL, 0x9DL, 300L, Int.MAX_VALUE.toLong())) {
            for (packageId in listOf(0L, 1L, 128L, 70_000L)) {
                assertTrue(allowed(0x01, WidgetFrames.ack4(magic, packageId)), "magic $magic package $packageId")
            }
        }
        assertFalse(allowed(0x01, bytes("08 04 10 2C 2A 04 08 01 10 01")), "flag 1")
        assertFalse(allowed(0x01, bytes("08 04 10 2C 2A 02 08 01")), "no flag")
        assertFalse(allowed(0x01, bytes("08 04 10 2C 2A 04 08 01 10 00 30 00")), "a field after 5")
        assertFalse(allowed(0x01, bytes("08 04 10 2C 32 04 08 01 10 00")), "field 6 for 5")
        assertFalse(allowed(0x01, bytes("08 04 10 AC 00 2A 04 08 01 10 00")), "an over-long magic varint")
    }

    @Test
    fun `the driver's own dashboard, calendar and Hey Even frames stay denied`() {
        val init = bytes("08 02 10 05 22 18 12 16 08 04 10 03 1A 03 01 02 03 20 04 2A 05 03 01 02 04 05 30 01 38 02")
        assertEquals(30, init.size, "the driver's init settings frame")
        assertFalse(allowed(0x01, init), "the driver's init settings [3,1,2,4,5]")
        val push = bytes("08 02 10 05 22 17 12 15 08 04 10 03 1A 03 01 02 03 20 04 2A 04 01 03 02 02 30 01 38 02")
        assertFalse(allowed(0x01, push), "sendDashboardDisplaySettings [1,3,2,2]")
        val clear = driver("CalendarProto", "calendarClear", 5, 1, 1)
        assertEquals(20, clear.size)
        assertFalse(allowed(0x01, clear), "calendarClear")
        assertFalse(allowed(0x01, bytes("08 0D 10 05 7A 02 08 01")), "news reset cmd 13")
        assertFalse(allowed(0x0C, bytes("08 02 10 05 22 04 08 01 10 00")), "the driver's 0x0C init frame (10 bytes)")
        assertFalse(allowed(0x07, driver("EvenAIProto", "setHeyEven", 5, false)), "0x07 CONFIG Hey Even off")
    }

    @Test
    fun `any title up to 200 bytes passes, an empty title, a count off the order's length and a repeat are denied`() {
        assertTrue(allowed(0x0C, WidgetFrames.list(0x2A, listOf(WidgetEntry(1, "Wayfinch widget ok")))), "a title")
        assertFalse(allowed(0x0C, WidgetFrames.list(0x2A, listOf(WidgetEntry(1, "")))), "an empty title")
        val countTwo = settings.copyOf().also { it[18] = 2 }
        assertFalse(allowed(0x01, countTwo), "count 2 with order [4]")
        val order = bytes("08 02 10 2A 22 15 12 13 08 04 10 03 1A 03 01 02 03 20 02 2A 02 04 03 30 00 38 01")
        assertTrue(allowed(0x01, order), "order [4,3], count 2")
        val repeat = bytes("08 02 10 2A 22 15 12 13 08 04 10 03 1A 03 01 02 03 20 02 2A 02 04 04 30 00 38 01")
        assertFalse(allowed(0x01, repeat), "order [4,4]")
    }

    @Test
    fun `every one-byte change of the prelude is denied`() {
        for (index in prelude.indices) {
            for (value in 0..255) {
                if (value.toByte() == prelude[index]) continue
                val changed = prelude.copyOf().also { it[index] = value.toByte() }
                assertFalse(allowed(0x01, changed), "byte $index = $value")
            }
        }
    }

    @Test
    fun `every other command of 0x01 and 0x0C is denied, both services stay classified`() {
        for (command in (0..20) - setOf(2, 4)) {
            assertFalse(allowed(0x01, byteArrayOf(0x08, command.toByte(), 0x10, 0x00)), "0x01 cmd $command")
        }
        for (command in (0..20) - setOf(2)) {
            assertFalse(allowed(0x0C, byteArrayOf(0x08, command.toByte(), 0x10, 0x00)), "0x0C cmd $command")
        }
        assertTrue(0x01 in FrameGuard.CLASSIFIED_SERVICES && 0x0C in FrameGuard.CLASSIFIED_SERVICES)
        assertEquals(setOf(2, 4), FrameGuard.ALLOWED[0x01])
        assertEquals(setOf(2), FrameGuard.ALLOWED[0x0C])
    }
}
