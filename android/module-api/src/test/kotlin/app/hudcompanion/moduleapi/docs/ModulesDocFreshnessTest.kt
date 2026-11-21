// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The page in the repository is what the manifests on the classpath generate; the CLI the Gradle tasks run agrees. A
 * `-PjvmOnly=true` build has no module on the classpath, so it skips the two comparisons with the page (T1.427).
 */
class ModulesDocFreshnessTest {
    private val docPath: String = requireNotNull(System.getProperty("modules.doc")) { "modules.doc is not set" }
    private val moduleIds: List<String> =
        requireNotNull(System.getProperty("modules.ids")) { "modules.ids is not set" }
            .split(",")
            .filter { it.isNotEmpty() }
    private val fullBuild: Boolean = System.getProperty("modules.fullBuild") == "true"

    private val messages = mutableListOf<String>()

    private fun run(vararg args: String): Int = runModulesDoc(args.toList()) { messages += it }

    @Test
    fun `docs modules md is what the registered modules generate`() {
        assumeTrue(fullBuild, "-PjvmOnly=true: no module on the classpath")
        val manifests = installedManifests()
        assertEquals(emptyList<String>(), unregisteredModules(moduleIds, manifests), "modules without a manifest")
        assertEquals(renderModulesDoc(manifests), File(docPath).readText(), "run :module-api:generateModulesDoc")
    }

    @Test
    fun `the check mode agrees with the page in the repository`() {
        assumeTrue(fullBuild, "-PjvmOnly=true: no module on the classpath")
        assertEquals(0, run("--check", docPath, "--modules", moduleIds.joinToString(",")), messages.toString())
    }

    @Test
    fun `one changed character in the page fails the check`(
        @TempDir dir: File,
    ) {
        val text = File(docPath).readText()
        val changed = File(dir, "modules.md")
        changed.writeText(text.replaceFirst("pre-alpha", "pre-alphA"))
        assertNotEquals(text, changed.readText())
        assertEquals(1, run("--check", changed.path))
        assertTrue(messages.single().contains("stale or missing"), messages.toString())
    }

    @Test
    fun `a missing page fails the check and write then check passes`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(1, run("--check", page.path))
        assertEquals(0, run("--write", page.path))
        assertEquals(renderModulesDoc(installedManifests()), page.readText())
        assertEquals(0, run("--check", page.path))
    }

    @Test
    fun `a module folder that registered nothing stops the generator`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(2, run("--write", page.path, "--modules", "ghost"))
        assertTrue(messages.single().contains("ghost"), messages.toString())
        assertFalse(page.exists())
    }

    @Test
    fun `bad arguments exit 2 with the usage`() {
        listOf(
            emptyList<String>(),
            listOf("--write"),
            listOf("--zap", docPath),
            listOf("--check", docPath, "--other", "x"),
            listOf("--check", docPath, "--modules"),
        ).forEach { args ->
            messages.clear()
            assertEquals(2, runModulesDoc(args) { messages += it }, args.toString())
            assertTrue(messages.single().startsWith("usage:"), messages.toString())
        }
    }
}
