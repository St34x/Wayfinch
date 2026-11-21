// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SAT-DT-155c-03, a wider net than the dev tripwire: every source set (not only `src/main`) of the link and skills
 * modules, both build scripts, and the spellings that name the contract without its package or `:module-api`.
 */
class LinkAndSkillsStayOutOfTheRegistryTest {
    private val roots = listOf(File("../hermeslink"), File("../skills"))

    @Test
    fun `no source set of the link or skills module names the registry, the contract or a module key`() {
        roots.forEach { assertTrue(File(it, "build.gradle.kts").isFile, "missing module ${it.path}") }
        val files = roots.flatMap { sources(it) }
        assertTrue(files.size >= MIN_FILES, "found only ${files.size} sources")
        val hits = files.flatMap { f -> hits(f.readText()).map { "${f.path}:$it" } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `the net catches each spelling it is meant to and ignores plain words`() {
        val caught =
            listOf(
                "import app.hudcompanion.moduleapi.registry.ModuleRegistry",
                "implementation(project(\":module-api\"))",
                "implementation(projects.moduleApi)",
                "private val registry: ModuleRegistry",
                "r.grantConsent(id, token)",
                "r.stopAllRevoked()",
                "settings.set(\"dashboard.cards\", id)",
                "store.put(\"\"\"face.slots.left\"\"\", v)",
                "prefs.edit().putString(\"modules.weather.on\", \"1\")",
                "val m: ModuleManifest = x",
            )
        caught.forEach { assertEquals(listOf(1), hits(it), it) }
        val plain =
            listOf(
                "val faceDown = true",
                "// modules in general, the dashboard of it",
                "fun enable(x: Int) = x",
            )
        plain.forEach { assertEquals(emptyList<Int>(), hits(it), it) }
    }

    @Test
    @Disabled("known gap N2: the scanned sources are not Gradle inputs of :module-api:test, a cached run skips it")
    fun `the module test task declares the link and skills sources as inputs`() {
        val script = File("build.gradle.kts").readText()
        roots.forEach { root ->
            val declared = Regex("""inputs\.(dir|files|file)\([^)]*${root.name}""").containsMatchIn(script)
            assertTrue(declared, "build.gradle.kts declares no input from ${root.name}")
        }
    }

    private fun sources(root: File): List<File> =
        root
            .walkTopDown()
            .onEnter { it.name != "build" }
            .filter { it.isFile && it.extension in setOf("kt", "kts") }
            .toList()

    private fun hits(text: String): List<Int> =
        text
            .lines()
            .withIndex()
            .filter { NET.containsMatchIn(it.value) }
            .map { it.index + 1 }

    private companion object {
        const val MIN_FILES = 100
        val NET =
            Regex(
                listOf(
                    """moduleapi""",
                    """module-api""",
                    """\bmoduleApi\b""",
                    """\bModule(Registry|Manifest)\b""",
                    """\b(grantConsent|stopAllRevoked)\b""",
                    "\"(dashboard|face|modules)\\.",
                    """dashboard\.cards""",
                ).joinToString("|"),
            )
    }
}
