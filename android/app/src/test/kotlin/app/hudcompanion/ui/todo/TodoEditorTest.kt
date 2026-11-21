// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.todo

import app.hudcompanion.R
import app.hudcompanion.modules.todo.MAX_ITEMS
import app.hudcompanion.modules.todo.MAX_TITLE
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.modules.todo.TodoList
import app.hudcompanion.todo.EntryRig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime

/** The PD-07 editor over the process's one book (T1.264b): the rules of the page without a view. */
class TodoEditorTest {
    @TempDir
    lateinit var dir: File

    private val now = LocalDateTime.of(2026, 11, 13, 12, 0)
    private val rig by lazy { EntryRig(dir) }
    private val editor by lazy { TodoEditor(rig.entry.book) { now } }

    private fun fill(vararg titles: String) = titles.forEach { assertNull(editor.add(it, null)) }

    private fun titles() = editor.rows().map { it.title }

    @Test
    fun `an added item is a row and survives a store reopen`() {
        fill("milk", "post")
        assertEquals(listOf("milk", "post"), titles())
        val stored = rig.reopened().list
        assertEquals(listOf("milk", "post"), stored.items.map { it.title })
    }

    @Test
    fun `tick makes an item done and hidden and keeps it out of the rows`() {
        fill("a", "b", "c")
        val b = editor.rows()[1].id
        assertNull(editor.tick(b))
        assertEquals(listOf("a", "c"), titles())
        val items = rig.entry.book.list.items
        assertEquals(true, items.single { it.id == b }.done)
    }

    @Test
    fun `delete removes the item and a second delete is refused as gone`() {
        fill("a", "b")
        val a = editor.rows()[0].id
        assertNull(editor.delete(a))
        assertEquals(listOf("b"), titles())
        assertEquals(Refusal.NO_SUCH_ITEM, editor.delete(a))
    }

    @Test
    fun `shift moves among the open items, skips hidden done ones and stops at both ends`() {
        fill("a", "b", "c", "d")
        editor.tick(editor.rows()[1].id) // b is done and hidden between a and c
        assertEquals(listOf("a", "c", "d"), titles())
        assertNull(editor.shift(editor.rows()[2].id, -1)) // d above c
        assertEquals(listOf("a", "d", "c"), titles())
        assertNull(editor.shift(editor.rows()[0].id, 5)) // a to the end
        assertEquals(listOf("d", "c", "a"), titles())
        assertNull(editor.shift(editor.rows()[0].id, -3)) // already first
        assertEquals(listOf("d", "c", "a"), titles())
        val stored = rig.reopened().list
        assertEquals(listOf("d", "c", "a"), stored.open.map { it.title })
    }

    @Test
    fun `a due time shows as a due line and is the next time it is that time`() {
        assertNull(editor.add("later", LocalTime.of(18, 0)))
        assertNull(editor.add("tomorrow", LocalTime.of(9, 30)))
        assertEquals(listOf("Today, 18:00", "Tmr, 09:30"), editor.rows().map { it.due })
        assertEquals(LocalDateTime.of(2026, 11, 13, 18, 0), nextOccurrence(LocalTime.of(18, 0), now))
        assertEquals(LocalDateTime.of(2026, 11, 14, 12, 0), nextOccurrence(LocalTime.of(12, 0), now))
        assertEquals(LocalDateTime.of(2026, 11, 14, 11, 59), nextOccurrence(LocalTime.of(11, 59), now))
    }

    @Test
    fun `the book's refusals come back and the list stays as it was`() {
        assertEquals(Refusal.TITLE_BLANK, editor.add("   ", null))
        assertEquals(Refusal.TITLE_TOO_LONG, editor.add("x".repeat(MAX_TITLE + 1), null))
        repeat(MAX_ITEMS) { assertNull(editor.add("item $it", null)) }
        assertEquals(Refusal.LIST_FULL, editor.add("one more", null))
        assertEquals(MAX_ITEMS, editor.rows().size)
        assertEquals(Refusal.NO_SUCH_ITEM, editor.tick(-1))
        assertEquals(Refusal.NO_SUCH_ITEM, editor.shift(-1, 1))
    }

    @Test
    fun `after the revocation the page's editor edits nothing and the reopened store is empty`() {
        fill("secret one", "secret two")
        val old = editor.rows().map { it.id }
        val run = rig.seq.sequence.run()
        assertEquals(emptyList<Any>(), run.failures)
        assertEquals(emptyList<TodoRow>(), editor.rows())
        old.forEach {
            assertEquals(Refusal.NO_SUCH_ITEM, editor.tick(it))
            assertEquals(Refusal.NO_SUCH_ITEM, editor.delete(it))
            assertEquals(Refusal.NO_SUCH_ITEM, editor.shift(it, 1))
        }
        assertEquals(TodoList.EMPTY, rig.reopened().list)
    }

    @Test
    fun `every refusal has its own words`() {
        val ids = Refusal.entries.map { it.message() }
        assertEquals(Refusal.entries.size, ids.toSet().size)
        assertTrue(ids.all { it != 0 })
        assertEquals(R.string.app_todo_err_blank, Refusal.TITLE_BLANK.message())
    }

    @Test
    fun `a swipe deletes from half a row and a drag moves by whole rows`() {
        assertEquals(listOf(false, false, true, true), listOf(0f, 199f, 200f, -250f).map { swipeDeletes(it, 400) })
        assertEquals(false, swipeDeletes(500f, 0))
        assertEquals(listOf(0, 0, 1, -1, 3), listOf(10f, 27f, 31f, -60f, 170f).map { dragSteps(it, 56) })
        assertEquals(0, dragSteps(100f, 0))
    }
}
