// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The widget frames byte for byte against the bytes written out in the spec (widget-v1 section 3): the oracle is the
 * hex text there, never the builder. Also the whole transport frame of the prelude at sequence 0x92, built by the
 * driver's own transport (its CRC-16 over the payload only).
 */
class WidgetFramesTest {
    private fun hex(text: String): String = text.trim().split(Regex("\\s+")).joinToString(" ")

    private fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    private val prelude = "08 02 10 9C 01 22 0A 1A 08 12 06 12 04 08 00 10 00"
    private val settingsTail = "22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 04 30 00 38 01"
    private val listTail =
        "22 25 08 01 10 01 1A 1F 08 01 10 00 18 00 20 00 2A 13 57 61 79 66 69 6E 63 68 20 77 69 64 67 65 74 20 4F 4B " +
            "00 38 02"

    @Test
    fun `the prelude is the 17 bytes of the vendor capture with its fixed magic 156`() {
        assertEquals(hex(prelude), hex(WidgetFrames.prelude()))
        assertEquals(17, WidgetFrames.prelude().size)
    }

    @Test
    fun `the prelude frame at sequence 0x92 is the golden frame and ends with the CRC A1 42`() {
        val transport = Class.forName("app.hudcompanion.g2driver.sgcs.EvenBLETransport")
        val instance = transport.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        val build =
            transport
                .getDeclaredMethod(
                    "buildPackets",
                    java.lang.Byte.TYPE,
                    java.lang.Byte.TYPE,
                    ByteArray::class.java,
                    java.lang.Boolean.TYPE,
                ).apply { isAccessible = true }
        val packets = build.invoke(instance, 0x92.toByte(), 0x01.toByte(), WidgetFrames.prelude(), true) as List<*>
        assertEquals(1, packets.size)
        assertEquals(hex("AA 21 92 13 01 01 01 20 $prelude A1 42"), hex(packets.single() as ByteArray))
    }

    @Test
    fun `the settings frame at magic 0x2A, 24 h, Celsius is the 26 bytes of the spec`() {
        val frame = WidgetFrames.settings(0x2A, twelveHour = false, metric = true)
        assertEquals(hex("08 02 10 2A $settingsTail"), hex(frame))
        assertEquals(26, frame.size)
    }

    @Test
    fun `with 12 h byte 23 is 01, with Fahrenheit byte 25 is 02`() {
        val twelve = WidgetFrames.settings(0x2A, twelveHour = true, metric = true)
        assertEquals(1, twelve[23].toInt())
        assertEquals(hex("08 02 10 2A $settingsTail").replaceRange(69, 71, "01"), hex(twelve))
        assertEquals(2, WidgetFrames.settings(0x2A, twelveHour = false, metric = false)[25].toInt())
    }

    @Test
    fun `the settings frame at magic 0x9D has 27 bytes with the magic as 9D 01`() {
        val frame = WidgetFrames.settings(0x9D, twelveHour = false, metric = true)
        assertEquals(hex("08 02 10 9D 01 $settingsTail"), hex(frame))
        assertEquals(27, frame.size)
    }

    @Test
    fun `the list frame at magic 0x2A is the 43 bytes of the spec, at 0x9D 44 bytes`() {
        assertEquals(hex("08 02 10 2A $listTail"), hex(WidgetFrames.list(0x2A)))
        assertEquals(43, WidgetFrames.list(0x2A).size)
        assertEquals(hex("08 02 10 9D 01 $listTail"), hex(WidgetFrames.list(0x9D)))
        assertEquals(44, WidgetFrames.list(0x9D).size)
    }

    @Test
    fun `the answer to a command 3 carries its magic and package id`() {
        assertEquals(hex("08 04 10 2C 2A 04 08 01 10 00"), hex(WidgetFrames.ack4(0x2C, 1)))
        assertEquals(hex("08 04 10 9D 01 2A 05 08 80 01 10 00"), hex(WidgetFrames.ack4(0x9D, 128)))
    }

    @Test
    fun `the settings frame with no widget left is the 23 bytes of the research, count 0 and no order field`() {
        val none = "08 02 10 2A 22 11 12 0F 08 04 10 03 1A 03 01 02 03 20 00 30 00 38 01"
        val frame = WidgetFrames.settings(0x2A, twelveHour = false, metric = true, order = emptyList())
        assertEquals(hex(none), hex(frame))
        assertEquals(23, frame.size)
        val twelveFahrenheit = WidgetFrames.settings(0x2A, twelveHour = true, metric = false, order = emptyList())
        assertEquals(hex(none.dropLast(8) + "01 38 02"), hex(twelveFahrenheit))
    }

    @Test
    fun `the order is data, count is its length and Reminders keeps its place among the other types`() {
        val calendar = "08 02 10 2A 22 14 12 12 08 04 10 03 1A 03 01 02 03 20 01 2A 01 03 30 00 38 01"
        assertEquals(hex(calendar), hex(WidgetFrames.settings(0x2A, false, true, listOf(3))))
        val both = "08 02 10 2A 22 15 12 13 08 04 10 03 1A 03 01 02 03 20 02 2A 02 03 04 30 00 38 01"
        assertEquals(hex(both), hex(WidgetFrames.settings(0x2A, false, true, listOf(3, 4))))
        assertEquals(hex("08 02 10 2A $settingsTail"), hex(WidgetFrames.settings(0x2A, false, true, listOf(4))))
    }

    @Test
    fun `a list of two entries carries both uids, indexes 0 and 1 and their titles with 00`() {
        val item1 = "08 01 10 00 18 00 20 00 2A 02 41 00 38 02"
        val item2 = "08 07 10 01 18 00 20 00 2A 03 42 62 00 38 02"
        val want = "08 02 10 2A 22 25 08 01 10 02 1A 0E $item1 1A 0F $item2"
        val frame = WidgetFrames.list(0x2A, listOf(WidgetEntry(1, "A"), WidgetEntry(7, "Bb")))
        assertEquals(hex(want), hex(frame))
        assertEquals(43, frame.size)
    }

    @Test
    fun `a title is cut at 200 UTF-8 bytes without splitting a character, and a list takes the first 20 entries`() {
        val exact = WidgetFrames.list(1, listOf(WidgetEntry(1, "a".repeat(200))))
        assertEquals("a".repeat(200), String(exact.copyOfRange(exact.size - 203, exact.size - 3), Charsets.UTF_8))
        val long = WidgetFrames.list(1, listOf(WidgetEntry(1, "a".repeat(199) + "\u00e9")))
        val tail = "a".repeat(199).toByteArray() + byteArrayOf(0, 0x38, 2)
        assertEquals(hex(tail), hex(long.copyOfRange(long.size - 202, long.size)))
        assertEquals(hex("2A C8 01"), hex(long.copyOfRange(long.size - 205, long.size - 202)), "length 199 + 00")
        val many = (1L..25L).map { WidgetEntry(it, "t$it") }
        val twenty = WidgetFrames.list(1, many)
        assertEquals(WidgetFrames.list(1, many.take(20)).toList(), twenty.toList())
        assertEquals(hex("08 01 10 14"), hex(twenty.copyOfRange(7, 11)), "FULL_UPDATE, totalCount 20")
    }
}
