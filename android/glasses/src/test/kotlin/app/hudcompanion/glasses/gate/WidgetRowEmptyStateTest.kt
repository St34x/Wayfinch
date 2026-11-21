// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The gate rows of the empty state (operator order 2026-11-16, the research `widget-empty-state-references.md:83-89`):
 * the settings frame with any order of the known types 1..5 (count = its length, 0..5) passes, the 23-byte count-0
 * frame exactly; a list of 1 to 20 entries with distinct uids and titles of 1..200 bytes passes; everything else on
 * `0x01` / `0x0C` and the `0x1F` layout file stay denied. Oracles are hex written out here, not the builder.
 */
class WidgetRowEmptyStateTest {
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

    private val none = bytes("08 02 10 2A 22 11 12 0F 08 04 10 03 1A 03 01 02 03 20 00 30 00 38 01")

    /** Every order of distinct types out of 1..5, the empty one included (326 orders). */
    private fun orders(rest: List<Int> = listOf(1, 2, 3, 4, 5)): List<List<Int>> =
        listOf(emptyList<Int>()) + rest.flatMap { first -> orders(rest - first).map { listOf(first) + it } }

    /** True when [none] with byte [index] set to [value] is a frame the builder makes as well (magic, clock, unit). */
    private fun known(
        index: Int,
        value: Int,
    ): Boolean = index == 3 || (index == 20 && value in 0..1) || (index == 22 && value in 1..2)

    /** Every one-byte change of [none] that is not [known]. */
    private fun changes(): List<Pair<String, ByteArray>> =
        none.indices.flatMap { index ->
            (0..255)
                .filter { it.toByte() != none[index] && !known(index, it) }
                .map { value -> "byte $index = $value" to none.copyOf().also { it[index] = value.toByte() } }
        }

    @Test
    fun `the count-0 settings frame of the research passes exactly, every one-byte change of it is denied`() {
        assertTrue(allowed(0x01, none))
        assertEquals("ALLOW svc=0x01 cmd=2 bytes=23", guard.decide(0x01, none).line)
        for ((name, changed) in changes()) assertFalse(allowed(0x01, changed), name)
    }

    @Test
    fun `every order of distinct known types passes for every magic 0 to 255, both clocks and both units`() {
        val all = orders()
        assertEquals(326, all.size)
        val magics = listOf(0L, 0x2AL, 127L, 128L, 255L)
        val clocks = listOf(true, false)
        val variants = magics.flatMap { m -> clocks.flatMap { t -> listOf(m to t to true, m to t to false) } }
        for (order in all) {
            for ((magicTwelve, metric) in variants) {
                val (magic, twelve) = magicTwelve
                assertTrue(allowed(0x01, WidgetFrames.settings(magic, twelve, metric, order)), "$order $magic")
            }
        }
        assertFalse(allowed(0x01, WidgetFrames.settings(256, false, true, emptyList())), "magic 256")
    }

    @Test
    fun `an unknown type, a repeated type, six types or a count that is not the order's length are denied`() {
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, false, true, listOf(6))), "type 6")
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, false, true, listOf(0))), "type 0")
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, false, true, listOf(3, 3))), "3 twice")
        assertFalse(allowed(0x01, WidgetFrames.settings(0x2A, false, true, listOf(1, 2, 3, 4, 5, 1))), "six")
        val countOneNoOrder = none.copyOf().also { it[18] = 1 }
        assertFalse(allowed(0x01, countOneNoOrder), "count 1, no order field")
        val emptyOrderField = bytes("08 02 10 2A 22 13 12 11 08 04 10 03 1A 03 01 02 03 20 00 2A 00 30 00 38 01")
        assertFalse(allowed(0x01, emptyOrderField), "an empty order field written out")
    }

    @Test
    fun `lists of 1 to 20 entries with distinct uids pass, 21 items, a repeated uid and uid 0 are denied`() {
        for (n in 1..20) {
            val entries = (1L..n).map { WidgetEntry(it * 3, "task $it") }
            assertTrue(allowed(0x0C, WidgetFrames.list(0x2A, entries)), "$n items")
        }
        val item = { uid: Int, index: Int -> "1A 0E 08 ${hex(uid)} 10 ${hex(index)} 18 00 20 00 2A 02 41 00 38 02" }
        assertTrue(allowed(0x0C, fullUpdate(listOf(item(1, 0), item(2, 1)))), "the hand-built two-item list")
        assertFalse(allowed(0x0C, fullUpdate(listOf(item(1, 0), item(1, 1)))), "uid 1 twice")
        assertFalse(allowed(0x0C, fullUpdate(listOf(item(0, 0)))), "uid 0")
        assertFalse(allowed(0x0C, fullUpdate(listOf(item(1, 1)))), "index 1 for the first item")
        assertFalse(allowed(0x0C, fullUpdate((0 until 21).map { item(it + 1, it) })), "21 items")
    }

    /** A hand-built FULL_UPDATE at magic 0x2A of the hex [items] (each `1A <len> <item>`). */
    private fun fullUpdate(items: List<String>): ByteArray {
        val body = bytes("08 01 10 ${hex(items.size)} " + items.joinToString(" "))
        return bytes("08 02 10 2A 22 ${len(body.size)}") + body
    }

    @Test
    fun `a title of 200 bytes passes, 201 bytes, a title without its 00 and a non-UTF-8 title are denied`() {
        assertTrue(allowed(0x0C, WidgetFrames.list(1, listOf(WidgetEntry(1, "a".repeat(200))))))
        val long = "a".repeat(201).toByteArray() + 0.toByte()
        val item = bytes("08 01 10 00 18 00 20 00 2A CA 01") + long + bytes("38 02")
        val body = bytes("08 01 10 01 1A ${len(item.size)}") + item
        val frame = bytes("08 02 10 01 22 ${len(body.size)}") + body
        assertFalse(allowed(0x0C, frame), "201 bytes")
        assertFalse(allowed(0x0C, bytes("08 02 10 2A 22 0F 08 01 10 01 1A 09 08 01 10 00 2A 01 41 38 02")), "no 00")
        val bad = bytes("08 02 10 2A 22 15 08 01 10 01 1A 0F 08 01 10 00 18 00 20 00 2A 03 C3 28 00 38 02")
        assertFalse(allowed(0x0C, bad), "C3 28 is not UTF-8")
    }

    @Test
    fun `the empty full update, ADD, MODIFY, DELETE, 0x0C commands 1 and 3, 0x01 command 13 and 0x1F stay denied`() {
        assertFalse(allowed(0x0C, bytes("08 02 10 2A 22 04 08 01 10 00")), "empty FULL_UPDATE")
        val one = "1A 0E 08 01 10 00 18 00 20 00 2A 02 41 00 38 02"
        for (type in 2..4) {
            assertFalse(allowed(0x0C, bytes("08 02 10 2A 22 14 08 0$type 10 01 $one")), "dataType $type")
        }
        assertFalse(allowed(0x0C, bytes("08 01 10 2A 1A 04 08 01 18 01")), "0x0C cmd 1 ITEM")
        assertFalse(allowed(0x0C, bytes("08 03 10 2A 2A 04 08 02 10 01")), "0x0C cmd 3 EVENT")
        assertFalse(allowed(0x01, bytes("08 0D 10 05 7A 02 08 01")), "0x01 cmd 13")
        assertFalse(allowed(0x1F, bytes("08 01 10 2A 1A 02 08 00")), "0x1F layout file")
        assertEquals(setOf(0), FrameGuard.ALLOWED[0x1F])
    }

    private fun hex(value: Int): String = "%02X".format(value)

    /** A length as a protobuf varint in hex (one or two bytes). */
    private fun len(value: Int): String =
        if (value < 128) hex(value) else "${hex(value % 128 + 128)} ${hex(value / 128)}"
}
