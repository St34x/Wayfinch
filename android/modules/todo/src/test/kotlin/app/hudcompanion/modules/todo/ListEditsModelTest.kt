// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime
import kotlin.random.Random

/** The list, the book and the card rows against a plain model, over a seeded random run of edits. */
class ListEditsModelTest {
    @TempDir
    lateinit var dir: File

    private data class Row(
        val id: Long,
        val title: String,
        val done: Boolean,
    )

    private fun TodoList.rows(): List<Row> = items.map { Row(it.id, it.title, it.done) }

    @Test
    fun `300 random edits follow the model, survive a reopen and the card shows the open titles in order`() {
        val random = Random(264)
        val rig = StoreRig(dir)
        val book = rig.book()
        val module = TodoModule(book, { null }) { LocalDateTime.of(2026, 11, 11, 12, 0) }
        val widget = requireNotNull(module.widget)
        val model = mutableListOf<Row>()
        repeat(300) { step ->
            val pick = random.nextInt(10)
            val target = model.randomOrNull(random)?.id ?: 999L
            when {
                pick < 4 -> add(book, model, "t$step")
                pick < 6 -> tick(book, model, target)
                pick < 8 -> delete(book, model, target)
                else -> move(book, model, target, random.nextInt(-2, model.size + 2))
            }
            assertEquals(model, book.list.rows(), "step $step")
            assertTrue(book.list.items.size <= MAX_ITEMS)
            assertEquals(model.filterNot { it.done }.map { "$MARKER ${it.title}" }, widget.card(8).rows, "step $step")
        }
        assertEquals(book.list, rig.book().list)
    }

    private fun add(
        book: TodoBook,
        model: MutableList<Row>,
        title: String,
    ) {
        val result = book.edit { it.add(title) }
        if (model.size >= MAX_ITEMS) {
            assertEquals(Edit.Refused(Refusal.LIST_FULL), result)
        } else {
            val items = (result as Edit.Done).list.items
            val id = items.last().id
            assertTrue(model.none { it.id == id }, "a live id was issued twice")
            model += Row(id, title, false)
        }
    }

    private fun tick(
        book: TodoBook,
        model: MutableList<Row>,
        id: Long,
    ) {
        val at = model.indexOfFirst { it.id == id }
        val result = book.edit { it.tick(id) }
        if (at < 0) {
            assertEquals(Edit.Refused(Refusal.NO_SUCH_ITEM), result)
        } else {
            model[at] = model[at].copy(done = true)
        }
    }

    private fun delete(
        book: TodoBook,
        model: MutableList<Row>,
        id: Long,
    ) {
        val at = model.indexOfFirst { it.id == id }
        val result = book.edit { it.delete(id) }
        if (at < 0) assertEquals(Edit.Refused(Refusal.NO_SUCH_ITEM), result) else model.removeAt(at)
    }

    private fun move(
        book: TodoBook,
        model: MutableList<Row>,
        id: Long,
        to: Int,
    ) {
        val at = model.indexOfFirst { it.id == id }
        val result = book.edit { it.move(id, to) }
        if (at < 0) {
            assertEquals(Edit.Refused(Refusal.NO_SUCH_ITEM), result)
        } else {
            val row = model.removeAt(at)
            model.add(to.coerceIn(0, model.size), row)
        }
    }

    @Test
    fun `a refused edit changes neither list nor file, the card hides ticked items and shows the alarm first`() {
        val rig = StoreRig(dir)
        val book = rig.book()
        book.add("keep")
        val onDisk = rig.files()
        listOf("", "   ", "z".repeat(MAX_TITLE + 1)).forEach { bad ->
            assertTrue(book.edit { it.add(bad) } is Edit.Refused, "title of ${bad.length}")
        }
        assertEquals(Edit.Refused(Refusal.NO_SUCH_ITEM), book.edit { it.tick(42) })
        assertEquals(onDisk.keys, rig.files().keys)
        assertTrue(onDisk.getValue("todo/items.bin").contentEquals(rig.files().getValue("todo/items.bin")))
        val alarm = LocalDateTime.of(2026, 11, 12, 6, 5, 59)
        val widget = requireNotNull(TodoModule(book, { alarm }) { LocalDateTime.of(2026, 11, 11, 12, 0) }.widget)
        assertEquals(listOf("Alarm 06:05", "$MARKER keep"), widget.card(8).rows)
        book.edit { it.tick(1) }
        assertEquals(listOf("Alarm 06:05"), widget.full().rows)
    }
}
