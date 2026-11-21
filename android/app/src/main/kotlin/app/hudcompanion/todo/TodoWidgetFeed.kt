// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.glasses.gate.WidgetEntries
import app.hudcompanion.glasses.gate.WidgetEntry
import app.hudcompanion.modules.todo.TodoList

/**
 * The to-do widget feed (row A of the widget diagnosis of 2026-11-20): the glasses widget entries follow the OPEN items
 * of the phone's to-do list. One entry per open item in the list's order, uid = the item's own stable id (above 0),
 * title as stored; on every change of the book (an edit on the phone or by voice, the revocation's wipe) the whole
 * entry list is replaced, so the widget run sends it again (`WidgetRun.listChanged`); a change that leaves the open
 * items as they were is not heard. The feed only reads the book (its one writer stays the PD-07 editor).
 */
internal object TodoWidgetFeed {
    /** The entries of [list]: its open items, in order. */
    fun entriesOf(list: TodoList): List<WidgetEntry> = list.open.map { WidgetEntry(it.id, it.title) }

    /** [entries] takes the open items of [entry]'s book now and after each change; returns the stop function. */
    fun follow(
        entry: TodoEntry,
        entries: WidgetEntries,
    ): () -> Unit {
        entries.replace(entriesOf(entry.book.list))
        return entry.watch { entries.replace(entriesOf(entry.book.list)) }
    }
}
