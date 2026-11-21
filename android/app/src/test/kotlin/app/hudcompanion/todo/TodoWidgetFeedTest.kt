// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetEntry
import app.hudcompanion.modules.todo.Edit
import app.hudcompanion.modules.todo.TodoBook
import app.hudcompanion.modules.todo.TodoList
import app.hudcompanion.modules.todo.add
import app.hudcompanion.service.GlassesOwner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Row A of the widget diagnosis of 2026-11-20: the glasses widget entries follow the OPEN items of the phone's to-do
 * list ([TodoWidgetFeed]) over the real entry and book ([EntryRig]); every change of the open items replaces the list,
 * a change that leaves them as they were leaves the entries as they were, and the process list never starts with the
 * debug entry.
 */
class TodoWidgetFeedTest {
    private fun TodoBook.idOf(title: String): Long = list.items.first { it.title == title }.id

    private fun TodoBook.change(change: (TodoList) -> Edit) = assertTrue(edit(change) is Edit.Done)

    @Test
    fun `the entries are the open items in order and follow an add, a tick, a delete and the wipe`(
        @TempDir dir: File,
    ) {
        val rig = EntryRig(dir)
        val book = rig.entry.book
        book.add("Buy milk")
        val entries = WidgetEntries(emptyList())
        TodoWidgetFeed.follow(rig.entry, entries)
        assertEquals(listOf(WidgetEntry(book.idOf("Buy milk"), "Buy milk")), entries.all(), "the list at start")
        book.add("Call Anna")
        assertEquals(listOf("Buy milk", "Call Anna"), entries.all().map { it.title }, "added")
        val milk = book.idOf("Buy milk")
        book.change { it.tick(milk) }
        assertEquals(listOf("Call Anna"), entries.all().map { it.title }, "a ticked item is no entry")
        book.change { it.delete(book.idOf("Call Anna")) }
        assertEquals(emptyList<WidgetEntry>(), entries.all(), "the last open item deleted")
        book.add("Water plants")
        assertEquals(listOf("Water plants"), entries.all().map { it.title })
        assertTrue(book.wipe())
        assertEquals(emptyList<WidgetEntry>(), entries.all(), "the revocation's wipe empties the widget")
    }

    @Test
    fun `a next-alarm change leaves the entries as they were, and the stop function ends the feed`(
        @TempDir dir: File,
    ) {
        val rig = EntryRig(dir)
        val entries = WidgetEntries(emptyList())
        val stop = TodoWidgetFeed.follow(rig.entry, entries)
        assertEquals(emptyList<WidgetEntry>(), entries.all(), "an empty book gives an empty list at start")
        rig.entry.book.add("Buy milk")
        val before = entries.all()
        rig.entry.onAlarmChanged()
        assertEquals(before, entries.all(), "the open items did not change")
        stop()
        rig.entry.book.add("Call Anna")
        assertEquals(before, entries.all(), "no feed after stop")
    }

    @Test
    fun `the uid is the item's own id and the debug entry is never added by the feed`(
        @TempDir dir: File,
    ) {
        val rig = EntryRig(dir)
        val book = rig.entry.book
        book.add("One")
        book.add("Two")
        val entries = WidgetEntries(emptyList())
        TodoWidgetFeed.follow(rig.entry, entries)
        assertEquals(book.list.open.map { it.id }, entries.all().map { it.uid })
        assertTrue(entries.all().none { it == WidgetEntries.TEST })
        assertEquals(book.list.open.map { WidgetEntry(it.id, it.title) }, TodoWidgetFeed.entriesOf(book.list))
    }

    @Test
    fun `the process list starts empty, so the debug test entry is never pushed in normal use`() {
        assertTrue(GlassesOwner.widgetEntries.all().none { it.uid == WidgetEntries.TEST.uid }, "the test entry")
    }
}
