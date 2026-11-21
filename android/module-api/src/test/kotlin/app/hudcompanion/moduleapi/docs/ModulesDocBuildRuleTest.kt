// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA checks of the T1.427 acceptance that read the build file and the page as text, apart from the manifests the
 * classpath serves: the module-api build file derives the modules from the folders (no id typed by hand, nothing
 * exported through the test fixtures), and the page of a full build names exactly the module folders.
 */
class ModulesDocBuildRuleTest {
    private val modulesDir = File(requireNotNull(System.getProperty("modules.dir")) { "modules.dir is not set" })
    private val page = File(requireNotNull(System.getProperty("modules.doc")) { "modules.doc is not set" })
    private val fullBuild: Boolean = System.getProperty("modules.fullBuild") == "true"

    private fun moduleFolders(): List<String> =
        modulesDir
            .listFiles()
            .orEmpty()
            .filter { File(it, "build.gradle.kts").isFile }
            .map { it.name }
            .sorted()

    private fun buildFileCode(): String =
        File(modulesDir.parentFile, "module-api/build.gradle.kts")
            .readLines()
            .joinToString("\n") { it.substringBefore("//") }

    @Test
    fun `no module id is typed by hand in the build file`() {
        val literal = Regex("\":modules:(?![\$\"])[A-Za-z0-9_-]").findAll(buildFileCode()).map { it.value }.toList()
        assertEquals(emptyList<String>(), literal, "a module project named in the build file")
    }

    @Test
    fun `the build file does not export a module through the test fixtures`() {
        val code = buildFileCode()
        assertFalse(
            Regex("testFixtures\\w*\"?\\s*\\(\\s*project\\(\\s*\":modules:").containsMatchIn(code),
            "a testFixtures configuration holds a module project: every consumer of the fixtures would get it",
        )
        assertTrue(code.contains("testRuntimeOnly"), "the modules join the :module-api test runtime")
    }

    @Test
    fun `the page of a full build has a table row and a facts block for each module folder and no other`() {
        assumeTrue(fullBuild, "-PjvmOnly=true: the page is judged by the full build")
        val lines = page.readLines()
        val tableIds = lines.filter { it.startsWith("| `") }.map { it.removePrefix("| `").substringBefore('`') }
        val factIds = lines.filter { it.startsWith("### `") }.map { it.removePrefix("### `").substringBefore('`') }
        assertEquals(moduleFolders(), tableIds.sorted(), "table rows")
        assertEquals(moduleFolders(), factIds.sorted(), "facts blocks")
    }
}
