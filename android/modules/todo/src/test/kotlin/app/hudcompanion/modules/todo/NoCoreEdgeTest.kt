// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

/** REV R5: the module's only project edge is `:module-api`; `:app` registers the wipe, so no `:core` type is named. */
class NoCoreEdgeTest {
    private val main = File(System.getProperty("todo.mainSources"))
    private val moduleDir = main.parentFile.parentFile.parentFile

    @Test
    fun `no source or build file of the module names the core`() {
        val core = "app.hudcompanion." + "core"
        val hits =
            moduleDir
                .walkTopDown()
                .onEnter { it.name != "build" }
                .filter { it.isFile && (it.extension == "kt" || it.extension == "kts") }
                .filter { it.readText().contains(core) || it.readText().contains("project(\":core\")") }
                .map { it.relativeTo(moduleDir).path }
                .toList()
        assertEquals(emptyList<String>(), hits)
    }
}
