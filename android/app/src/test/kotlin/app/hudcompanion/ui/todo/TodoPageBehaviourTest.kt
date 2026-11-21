// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.todo

import app.hudcompanion.modules.todo.NextAlarm
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.todo.EntryRig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime

/** The To-do page's promises to the user, one test each, read from the task's acceptance text. */
class TodoPageBehaviourTest {
    @TempDir
    lateinit var dir: File

    private val now = LocalDateTime.of(2026, 11, 13, 12, 0)
    private val rig by lazy { EntryRig(dir) }
    private val editor by lazy { TodoEditor(rig.entry.book) { now } }

    private fun titles() = editor.rows().map { it.title }

    @Test
    fun `an item added without a due time has no due line`() {
        assertNull(editor.add("milk", null))
        assertEquals(listOf("milk"), titles())
        assertNull(editor.rows().single().due)
    }

    @Test
    fun `an item added with a due time shows that time and keeps it after a restart`() {
        assertNull(editor.add("call", LocalTime.of(18, 45)))
        val due = editor.rows().single().due
        assertEquals(true, due?.contains("18:45"))
        val stored = rig.reopened().list
        assertEquals(LocalDateTime.of(2026, 11, 13, 18, 45), stored.items.single().due)
    }

    @Test
    fun `a ticked item stays hidden after a restart and leaves the open count`() {
        editor.add("a", null)
        editor.add("b", null)
        assertNull(editor.tick(editor.rows().first().id))
        assertEquals(listOf("b"), titles())
        val stored = rig.reopened().list
        assertEquals(listOf("b"), stored.open.map { it.title })
        assertEquals(1, rig.entry.book.list.open.size)
    }

    @Test
    fun `a deleted item is gone after a restart`() {
        editor.add("a", null)
        editor.add("b", null)
        assertNull(editor.delete(editor.rows().first().id))
        val stored = rig.reopened().list
        assertEquals(listOf("b"), stored.items.map { it.title })
    }

    @Test
    fun `a drag moves an item and the new order survives a restart`() {
        listOf("a", "b", "c").forEach { editor.add(it, null) }
        assertNull(editor.shift(editor.rows().first().id, dragSteps(60f, 50)))
        assertEquals(listOf("b", "a", "c"), titles())
        val stored = rig.reopened().list
        assertEquals(listOf("b", "a", "c"), stored.open.map { it.title })
    }

    @Test
    fun `a half row swipe deletes either way and a shorter one does not`() {
        assertEquals(true, swipeDeletes(-180f, 360))
        assertEquals(true, swipeDeletes(180f, 360))
        assertEquals(false, swipeDeletes(179f, 360))
    }

    @Test
    fun `an item the page adds is in the widget's book and the other way round`() {
        editor.add("from the page", null)
        val widget = rig.entry.module.widget
        assertEquals(1, widget?.card(4)?.rows?.size)
        rig.entry.book.edit { it.add("from the book", null) }
        assertEquals(listOf("from the page", "from the book"), titles())
    }

    @Test
    fun `a blank title is refused and adds no row`() {
        assertEquals(Refusal.TITLE_BLANK, editor.add("  ", null))
        assertEquals(emptyList<String>(), titles())
    }

    @Test
    fun `the next alarm is the system's and a change of it is not an edit of the list`() {
        var system: LocalDateTime? = null
        val own = EntryRig(File(dir, "alarm").apply { mkdirs() }, alarm = NextAlarm { system })
        assertNull(own.entry.nextAlarm())
        system = now.plusHours(7)
        assertEquals(now.plusHours(7), own.entry.nextAlarm())
        assertEquals(emptyList<Any>(), own.entry.book.list.items)
    }

    @Test
    fun `after the revocation a stale row of the page changes nothing and nothing comes back`() {
        editor.add("secret", null)
        val stale = editor.rows().single().id
        rig.seq.sequence.run()
        assertEquals(Refusal.NO_SUCH_ITEM, editor.tick(stale))
        assertEquals(Refusal.NO_SUCH_ITEM, editor.shift(stale, 1))
        assertEquals(emptyList<String>(), titles())
        assertEquals(emptyList<Any>(), rig.reopened().list.items)
    }
}
