// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import app.hudcompanion.modules.todo.SoftSealer
import app.hudcompanion.modules.todo.TodoBook
import app.hudcompanion.modules.todo.TodoList
import app.hudcompanion.modules.todo.TodoLog
import app.hudcompanion.modules.todo.TodoStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * SEC-264b-B1 = REV-264b-R1 (SAT-DT-264-03): the enrolment seam builds the to-do entry before every facade call
 * ([todoFirst], wired in `EnrolStarter`), so a revocation in a process that never opened PD-07 still leaves no item
 * once a new enrolment has cleared the revoked flag. A process here is a fresh [SequenceRig] over the same files.
 */
class TodoStartupWipeTest {
    @TempDir
    lateinit var dir: File

    private val sealer = SoftSealer()

    /** An earlier process stored two items; returns their titles. */
    private fun stored(): List<String> =
        EntryRig(dir, sealer)
            .entry
            .book
            .seed()
            .first

    private fun onDisk(): List<String> =
        TodoBook(TodoStore(dir, sealer, TodoLog {}))
            .list
            .items
            .map { it.title }

    /** What the seam builds: the entry of [process], reading that process's stored revoked flag. */
    private fun built(process: SequenceRig): () -> Unit = { EntryRig(dir, sealer, revoked = process.flag.isSet()) }

    @Test
    fun `no entry built, revoked, re-enrolled through the seam, then the entry is built and the store is empty`() {
        val titles = stored()
        val process = SequenceRig()
        assertEquals(emptyList<Any>(), process.sequence.run().failures)
        assertEquals(titles, onDisk(), "the revocation of this process had no to-do hook")
        todoFirst(built(process)) { assertTrue(process.flag.clearAfterNewEnrolment("e".repeat(64))) }
        assertFalse(process.flag.isSet())
        val page = EntryRig(dir, sealer, revoked = process.flag.isSet())
        assertEquals(TodoList.EMPTY, page.entry.book.list)
        assertEquals(emptyList<String>(), onDisk())
        assertTrue(sealer.destroyed, "the store key is still there")
    }

    @Test
    fun `the start-up build keeps the list and the key when the phone is not revoked`() {
        val titles = stored()
        val process = SequenceRig()
        assertFalse(todoFirst(built(process)) { process.flag.isSet() })
        assertEquals(titles, onDisk())
        assertFalse(sealer.destroyed)
    }

    @Test
    fun `the call runs only after the build and not at all when the build throws`() {
        val order = mutableListOf<String>()
        todoFirst({ order += "build" }) { order += "call" }
        assertThrows<IllegalStateException> { todoFirst({ error("no store") }) { order += "late call" } }
        assertEquals(listOf("build", "call"), order)
    }
}
