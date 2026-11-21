// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** SAT-DT-264-02 and "refused paths": the store lives only in credential-encrypted app-private storage. */
class StorePathRefusalTest {
    @TempDir
    lateinit var dir: File

    private fun build(path: String): TodoStore = TodoStore(File(path), SoftSealer()) {}

    @Test
    fun `device-protected, external and shared storage paths are refused, also with dots or no tail`() {
        val refused =
            listOf(
                "/data/user_de/0/app.example/files",
                "/data/user_de",
                "/data/user_de/",
                "/data//user_de/0/x",
                "/data/user/0/../../user_de/0/app.example/files",
                "/data/data/../user_de/0/app.example/files",
                "/data/user_de/./0/files",
                "/storage/emulated/0/Android/data/app.example/files",
                "/storage",
                "/sdcard",
                "/sdcard/Download",
                "/mnt/sdcard",
                "/mnt/user/0/primary",
            )
        refused.forEach { path ->
            assertThrows(IllegalArgumentException::class.java, { build(path) }, path)
        }
    }

    @Test
    fun `credential-encrypted app-private paths and look-alike prefixes are accepted`() {
        val accepted =
            listOf(
                "/data/user/0/app.example/files",
                "/data/data/app.example/files",
                "/data/user_dev/0/files",
                "/data/user_de_x/0/files",
                "/storagex/files",
                "/sdcard2/files",
                "/mntx/files",
                dir.path,
            )
        accepted.forEach { path -> build(path) }
    }

    @Test
    fun `a refused path creates and reads nothing, and an accepted one creates nothing until it saves`() {
        val before = dir.walkTopDown().toList()
        assertThrows(IllegalArgumentException::class.java) { TodoStore(File("/data/user_de/0/z"), SoftSealer()) {} }
        assertEquals(before, dir.walkTopDown().toList())
        val rig = StoreRig(dir)
        rig.store()
        assertTrue(rig.files().isEmpty())
        assertFalse(File(dir, "todo").exists())
    }
}
