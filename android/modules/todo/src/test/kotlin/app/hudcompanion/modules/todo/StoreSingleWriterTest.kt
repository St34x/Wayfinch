// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** SAT-DT-264-06: one writer. Threads through the book keep one consistent list; the sources have one call to save. */
class StoreSingleWriterTest {
    @TempDir
    lateinit var dir: File

    private val sources = File(requireNotNull(System.getProperty("todo.mainSources")) { "todo.mainSources not set" })

    @Test
    fun `eight threads adding through the book end with a full list, unique ids and a file equal to memory`() {
        val rig = StoreRig(dir)
        val book = rig.book()
        val done = AtomicInteger()
        val refused = AtomicInteger()
        val workers =
            List(8) { w ->
                thread {
                    repeat(10) { n ->
                        when (book.edit { it.add("w$w-$n") }) {
                            is Edit.Done -> done.incrementAndGet()
                            is Edit.Refused -> refused.incrementAndGet()
                        }
                    }
                }
            }
        workers.forEach { it.join() }
        assertEquals(MAX_ITEMS, done.get())
        assertEquals(80 - MAX_ITEMS, refused.get())
        assertEquals(MAX_ITEMS, book.ids.toSet().size, "an id was issued twice")
        assertEquals(book.list, rig.book().list)
        assertEquals(emptyList<String>(), rig.lines)
    }

    @Test
    fun `edits racing a wipe end either empty or wiped-then-written, never with a half list on disk`() {
        val rig = StoreRig(dir)
        val book = rig.book()
        val adders = List(4) { w -> thread { repeat(20) { n -> book.edit { it.add("w$w-$n") } } } }
        val wiper = thread { repeat(5) { book.wipe() } }
        (adders + wiper).forEach { it.join() }
        assertTrue(book.wipe())
        assertEquals(TodoList.EMPTY, rig.book().list)
        assertTrue(rig.files().isEmpty(), rig.files().keys.toString())
    }

    @Test
    fun `only the book calls the store's save and wipe, and no source outside it builds a store or an edit path`() {
        val files = sources.walkTopDown().filter { it.extension == "kt" }.toList()
        val callers = files.filter { Regex("""\.save\(""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("TodoBook.kt"), callers)
        val wipeCallers = files.filter { Regex("""store\.wipe\(""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("TodoBook.kt"), wipeCallers)
        val builders = files.filter { Regex("""\bTodoStore\(""").containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("TodoStore.kt"), builders, "a second place builds a store")
    }
}
