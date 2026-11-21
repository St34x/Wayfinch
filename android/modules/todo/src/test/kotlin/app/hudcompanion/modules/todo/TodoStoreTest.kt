// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime

/** The sealed store: survives a reopen, holds no plain byte, refuses bad places, reads a bad file as empty. */
class TodoStoreTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `items survive a store reopen in order with done and due`() {
        val rig = StoreRig(dir)
        val due = LocalDateTime.of(2026, 11, 12, 9, 30)
        val first = rig.book()
        first.add("Buy milk", due)
        first.add("Call the bank")
        first.edit { it.tick(1) }
        first.edit { it.move(2, 0) }
        val reopened = rig.book().list
        assertEquals(first.list, reopened)
        assertEquals(listOf("Call the bank", "Buy milk"), reopened.items.map { it.title })
        assertEquals(due, reopened.items[1].due)
        assertTrue(reopened.items[1].done)
    }

    @Test
    fun `SAT-DT-264-02 the store file holds no plain title and lives under the given private dir`() {
        val rig = StoreRig(dir)
        val title = canary()
        rig.book().add(title)
        val files = rig.files()
        assertEquals(setOf("todo/items.bin"), files.keys.map { it.replace(File.separatorChar, '/') }.toSet())
        files.values.forEach { assertFalse(String(it, Charsets.ISO_8859_1).contains(title), "plain title on disk") }
        files.values.forEach { assertFalse(String(it, Charsets.UTF_8).contains(title), "plain title on disk") }
    }

    @Test
    fun `SAT-DT-264-02 a device-protected or external directory is refused`() {
        listOf("/data/user_de/0/app.x/files", "/storage/emulated/0/x", "/sdcard/x", "/data/user_de/0/a/../b").forEach {
            assertThrows(IllegalArgumentException::class.java, { TodoStore(File(it), SoftSealer(), {}) }, it)
        }
        TodoStore(File("/data/user/0/app.x/files"), SoftSealer()) {}
    }

    @Test
    fun `SAT-DT-264-05 a 1 MiB store file reads as the empty list with one log line and is not read`() {
        val rig = StoreRig(dir)
        File(dir, "todo").mkdirs()
        File(dir, "todo/items.bin").writeBytes(ByteArray(1024 * 1024) { 7 })
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(listOf("todo store unreadable error=size"), rig.lines)
    }

    @Test
    fun `SAT-DT-264-05 a damaged or foreign file reads as empty, never throws`() {
        val rig = StoreRig(dir)
        rig.book().add("a")
        val file = File(dir, "todo/items.bin")
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })
        assertEquals(TodoList.EMPTY, rig.store().load())
        file.writeBytes(rig.sealer.seal(byteArrayOf(0, 0, 0, 1, 0, 0, 0, 99)))
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertEquals(2, rig.lines.count { it.startsWith("todo store unreadable") }, rig.lines.toString())
    }

    @Test
    fun `SAT-DT-264-03 the wipe writes its flag before the key and the files go`() {
        val rig = StoreRig(dir)
        rig.book().add("a")
        val seen = mutableListOf<Boolean>()
        rig.sealer.onDestroy = { seen += File(dir, "todo/wipe-pending").exists() }
        assertTrue(rig.store().wipe())
        assertEquals(listOf(true), seen, "flag first")
        assertTrue(rig.files().isEmpty(), rig.files().keys.toString())
        assertTrue(rig.sealer.destroyed)
    }

    @Test
    fun `SAT-DT-264-03 a crash mid-wipe leaves no readable item and refuses writes until the re-run`() {
        val rig = StoreRig(dir)
        rig.book().add("Renew passport")
        File(dir, "todo/wipe-pending").createNewFile() // the process died right after the flag
        assertEquals(TodoList.EMPTY, rig.store().load(), "an item is readable after a cut wipe")
        assertFalse(rig.store().save(TodoList.EMPTY))
        rig.sealer.failDestroy = 1
        assertFalse(rig.store().wipe())
        assertFalse(rig.sealer.destroyed)
        assertTrue(File(dir, "todo/wipe-pending").exists(), "a failed wipe keeps its flag")
        assertEquals(TodoList.EMPTY, rig.store().load())
        assertTrue(rig.store().wipe())
        assertTrue(rig.files().isEmpty())
        assertTrue(rig.store().save(TodoList.EMPTY), "a finished wipe clears its flag")
    }

    @Test
    fun `log lines never carry a title`() {
        val rig = StoreRig(dir)
        val title = canary()
        rig.book().add(title)
        rig.sealer.failDestroy = 1
        rig.store().wipe()
        rig.store().wipe()
        assertTrue(rig.lines.isNotEmpty())
        rig.lines.forEach { assertFalse(it.contains(title), it) }
    }
}
