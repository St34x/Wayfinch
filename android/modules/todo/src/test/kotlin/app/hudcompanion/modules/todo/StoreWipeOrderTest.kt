// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** SAT-DT-264-03 at the store: the flag comes first, a cut wipe leaves nothing readable, the re-run ends it. */
class StoreWipeOrderTest {
    @TempDir
    lateinit var dir: File

    private fun filled(rig: SpyRig): TodoBook = rig.book().also { it.add("Renew passport") }

    @Test
    fun `at the moment the key is destroyed the flag is on disk and the sealed file is still there`() {
        val rig = SpyRig(dir)
        val store = filled(rig).let { rig.store() }
        var flagThen: Boolean? = null
        var fileThen: Boolean? = null
        rig.sealer.atDestroy = {
            flagThen = pendingFlag(dir).exists()
            fileThen = itemsFile(dir).exists()
        }
        assertTrue(store.wipe())
        assertEquals(true, flagThen, "flag not written before the key was destroyed")
        assertEquals(true, fileThen, "the wipe deleted files before it destroyed the key")
        assertEquals(emptySet<String>(), rig.paths(), "flag and files must both be gone after a complete wipe")
    }

    @Test
    fun `a crash right after the flag leaves an intact key and file that still read as empty and refuse writes`() {
        val rig = SpyRig(dir)
        filled(rig)
        val sealedBefore = itemsFile(dir).readBytes()
        pendingFlag(dir).createNewFile() // the process died here: flag written, nothing else done
        val book = rig.book()
        assertEquals(TodoList.EMPTY, book.list)
        assertEquals(Edit.Refused(Refusal.NOT_STORED), book.edit { it.add("late") })
        assertTrue(sealedBefore.contentEquals(itemsFile(dir).readBytes()), "a refused save touched the file")
        assertTrue(rig.store().wipe())
        assertEquals(emptySet<String>(), rig.paths())
        assertTrue(rig.sealer.inner.destroyed)
        val after = rig.book()
        after.add("new")
        assertEquals(listOf("new"), rig.book().titles, "an old item came back after the wipe")
    }

    @Test
    fun `a crash after the key is gone but before the files are deleted is finished by the next wipe`() {
        val rig = SpyRig(dir)
        filled(rig)
        pendingFlag(dir).createNewFile()
        rig.sealer.inner.destroy()
        tempFile(dir).writeBytes(ByteArray(8))
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertTrue(rig.store().wipe())
        assertEquals(emptySet<String>(), rig.paths())
    }

    @Test
    fun `a wipe whose key destroy fails reports false, keeps the flag and refuses saves until a wipe succeeds`() {
        val rig = SpyRig(dir)
        val book = filled(rig)
        rig.sealer.inner.failDestroy = 1
        assertFalse(book.wipe())
        assertEquals(TodoList.EMPTY, book.list, "memory must be empty even when the disk wipe failed")
        assertTrue(pendingFlag(dir).exists())
        assertFalse(itemsFile(dir).exists(), "files go even when the key destroy threw")
        assertEquals(Edit.Refused(Refusal.NOT_STORED), book.edit { it.add("x") })
        assertEquals(TodoList.EMPTY, rig.book().list)
        assertTrue(book.wipe())
        assertTrue(book.edit { it.add("y") } is Edit.Done)
    }

    @Test
    fun `wipe is idempotent, works on a store never used and leaves no flag behind`() {
        val rig = SpyRig(dir)
        val store = rig.store()
        assertTrue(store.wipe())
        assertTrue(store.wipe())
        assertEquals(emptySet<String>(), rig.paths())
        filled(rig)
        assertTrue(store.wipe())
        assertTrue(store.wipe())
        assertEquals(emptySet<String>(), rig.paths())
        assertEquals(TodoList.EMPTY, rig.book().list)
    }

    @Test
    fun `book wipe tells its listeners once and the log of a wipe carries no title`() {
        val rig = SpyRig(dir)
        val book = filled(rig)
        var heard = 0
        book.onChange { heard++ }
        assertTrue(book.wipe())
        assertEquals(1, heard)
        assertTrue(rig.lines.isNotEmpty())
        rig.lines.forEach { assertFalse(it.contains("passport"), it) }
    }
}
