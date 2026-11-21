// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetEntry
import app.hudcompanion.modules.todo.Edit
import app.hudcompanion.service.GlassesOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Row A of the widget diagnosis of 2026-11-20 on the emulator: the process's to-do entry (the real sealed store, built
 * off the main thread) feeds the process's glasses widget entries; an item added through the one book is an entry
 * with its own id at once, and deleted it is gone. No glasses: only the entry list the widget run would send.
 */
class TodoWidgetFeedInstrumentedTest {
    @Test
    fun anAddedOpenItemIsAWidgetEntryAndDeletedItIsGone() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val book = TodoEntry.get(context).book
        val title = "feed-" + System.nanoTime()
        val added = book.edit { it.add(title) }
        assertTrue(added is Edit.Done)
        val items = book.list.items
        val id = items.first { it.title == title }.id
        assertTrue(WidgetEntry(id, title) in GlassesOwner.widgetEntries.all())
        assertTrue(book.edit { it.delete(id) } is Edit.Done)
        val uids = GlassesOwner.widgetEntries.all().map { it.uid }
        assertEquals(emptyList<Long>(), uids.filter { it == id })
        assertTrue(GlassesOwner.widgetEntries.all().none { it == WidgetEntries.TEST })
    }
}
