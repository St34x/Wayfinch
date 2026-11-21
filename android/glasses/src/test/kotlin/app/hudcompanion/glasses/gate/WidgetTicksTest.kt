// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The tick report of the quick list read from bytes of the references, not from our builder:
 * even-g2-protocol `tests/test_g2_offline.py:89-92` (ITEM `{1:1, 2:7, 3:{1:9, 3:1}}` reads as uid 9 done), the
 * MULT_ITEMS form of `apps/quicklist.py:185-197`, and our own list ack from the operator's device log
 * (`glasses-log.jsonl:16422-16440`, research `widget-empty-state-references.md:29`), which is no tick.
 */
class WidgetTicksTest {
    private fun bytes(text: String): ByteArray =
        text
            .trim()
            .split(Regex("\\s+"))
            .map { it.toInt(16).toByte() }
            .toByteArray()

    @Test
    fun `the ITEM report of the reference test reads as uid 9 ticked done`() {
        assertEquals(listOf(9L), WidgetTicks.completed(bytes("08 01 10 07 1A 04 08 09 18 01")))
    }

    @Test
    fun `a MULT_ITEMS report gives every item ticked done in its order and skips the ones not done`() {
        val items = "1A 04 08 01 18 01 1A 04 08 05 18 00 1A 06 08 03 10 02 18 01"
        val payload = bytes("08 02 10 30 22 18 08 03 10 03 $items")
        assertEquals(listOf(1L, 3L), WidgetTicks.completed(payload))
    }

    @Test
    fun `our own list ack from the device log, an undone tick, an EVENT and a broken frame are no ticks`() {
        assertEquals(emptyList<Long>(), WidgetTicks.completed(bytes("08 02 10 54 22 04 08 01 10 01")), "the ack")
        assertEquals(emptyList<Long>(), WidgetTicks.completed(bytes("08 01 10 07 1A 04 08 09 18 00")), "not done")
        assertEquals(emptyList<Long>(), WidgetTicks.completed(bytes("08 03 10 08 2A 04 08 02 10 02")), "EVENT")
        assertEquals(emptyList<Long>(), WidgetTicks.completed(bytes("08 01 10 07 1A 09 08 09")), "cut short")
        assertEquals(emptyList<Long>(), WidgetTicks.completed(bytes("08 01 10 07 1A 02 18 01")), "no uid")
    }
}
