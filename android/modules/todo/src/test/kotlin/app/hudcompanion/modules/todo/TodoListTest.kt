// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The list's edits and caps (SAT-DT-264-05: title <= 120 characters, <= 50 items, refused, never cut). */
class TodoListTest {
    private fun TodoList.added(title: String): TodoList = (add(title) as Edit.Done).list

    @Test
    fun `add, tick, delete and move keep ids and order`() {
        val list =
            TodoList.EMPTY
                .added("a")
                .added("b")
                .added("c")
        assertEquals(listOf(1L, 2L, 3L), list.items.map { it.id })
        val moved = (list.move(3, 0) as Edit.Done).list
        assertEquals(listOf("c", "a", "b"), moved.items.map { it.title })
        assertEquals(listOf("c", "b", "a"), (moved.move(1, 99) as Edit.Done).list.items.map { it.title })
        val ticked = (moved.tick(1) as Edit.Done).list
        assertEquals(listOf("c", "b"), ticked.open.map { it.title })
        assertEquals(listOf("c", "b"), (ticked.delete(1) as Edit.Done).list.items.map { it.title })
        assertEquals(Edit.Refused(Refusal.NO_SUCH_ITEM), list.tick(42))
    }

    @Test
    fun `SAT-DT-264-05 caps refuse a blank or too long title and a 51st item`() {
        assertEquals(Edit.Refused(Refusal.TITLE_BLANK), TodoList.EMPTY.add("  "))
        assertEquals(Edit.Refused(Refusal.TITLE_TOO_LONG), TodoList.EMPTY.add("x".repeat(MAX_TITLE + 1)))
        assertEquals(
            MAX_TITLE,
            TodoList.EMPTY
                .added("x".repeat(MAX_TITLE))
                .items
                .single()
                .title.length,
        )
        val full = (1..MAX_ITEMS).fold(TodoList.EMPTY) { l, i -> l.added("item $i") }
        assertEquals(Edit.Refused(Refusal.LIST_FULL), full.add("one more"))
    }
}
