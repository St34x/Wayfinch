// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The app's widget entry list: the test entry by default, a tick removes by uid, an add appends, each change heard. */
class WidgetEntriesTest {
    @Test
    fun `the list starts with the test entry, uid 1, and the order with Reminders only`() {
        val entries = WidgetEntries()
        assertEquals(listOf(WidgetEntry(1, "Wayfinch widget OK")), entries.all())
        assertEquals(listOf(4), entries.order)
    }

    @Test
    fun `done removes the entry of that uid once and tells the hook, an unknown uid changes nothing`() {
        val entries = WidgetEntries(listOf(WidgetEntry(1, "a"), WidgetEntry(5, "b")))
        var heard = 0
        entries.onChange = { heard++ }
        assertTrue(entries.done(1))
        assertEquals(listOf(WidgetEntry(5, "b")), entries.all())
        assertFalse(entries.done(1), "a second tick of the same uid")
        assertFalse(entries.done(9), "an unknown uid")
        assertEquals(1, heard)
    }

    @Test
    fun `add appends and is heard, a repeated uid, uid 0, the No tasks uid and a blank title are refused`() {
        val entries = WidgetEntries(emptyList())
        var heard = 0
        entries.onChange = { heard++ }
        assertTrue(entries.add(WidgetEntries.TEST))
        assertTrue(entries.add(WidgetEntry(2, "second")))
        assertFalse(entries.add(WidgetEntry(1, "again")), "uid 1 is there")
        assertFalse(entries.add(WidgetEntry(0, "zero")))
        assertFalse(entries.add(WidgetEntry(WidgetEntries.NO_TASKS.uid, "reserved")))
        assertFalse(entries.add(WidgetEntry(3, "  ")))
        assertEquals(listOf(1L, 2L), entries.all().map { it.uid })
        assertEquals(2, heard)
        assertEquals("No tasks", WidgetEntries.NO_TASKS.title)
    }

    @Test
    fun `replace takes the new list in its order with the add rules and is heard once`() {
        val entries = WidgetEntries()
        var heard = 0
        entries.onChange = { heard++ }
        val next = listOf(WidgetEntry(7, "b"), WidgetEntry(3, "a"), WidgetEntry(7, "again"), WidgetEntry(0, "zero"))
        assertTrue(entries.replace(next + WidgetEntry(4, " ")))
        assertEquals(listOf(WidgetEntry(7, "b"), WidgetEntry(3, "a")), entries.all(), "the test entry is gone too")
        assertEquals(1, heard)
        assertTrue(entries.replace(emptyList()))
        assertEquals(emptyList<WidgetEntry>(), entries.all())
        assertEquals(2, heard)
    }

    @Test
    fun `replace with the list it already holds changes nothing and is not heard`() {
        val entries = WidgetEntries(listOf(WidgetEntry(3, "a"), WidgetEntry(7, "b")))
        var heard = 0
        entries.onChange = { heard++ }
        assertFalse(entries.replace(listOf(WidgetEntry(3, "a"), WidgetEntry(7, "b"))))
        assertFalse(WidgetEntries(emptyList()).replace(emptyList()))
        assertEquals(0, heard)
        assertTrue(entries.replace(listOf(WidgetEntry(7, "b"), WidgetEntry(3, "a"))), "a move is a change")
        assertTrue(entries.replace(listOf(WidgetEntry(7, "b2"), WidgetEntry(3, "a"))), "an edited title is a change")
        assertEquals(2, heard)
    }
}
