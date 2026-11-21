// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The classpath rule of `module-api/build.gradle.kts` (T1.427): a full build expects every folder
 * `android/modules/<id>/` with a build script and finds its module on the test classpath; a `-PjvmOnly=true` build
 * expects no id and finds no module.
 */
class ModulesDocClasspathTest {
    private val fullBuild: Boolean =
        when (val mode = System.getProperty("modules.fullBuild")) {
            "true" -> true
            "false" -> false
            else -> error("modules.fullBuild is not true or false: $mode")
        }
    private val moduleIds: List<String> =
        requireNotNull(System.getProperty("modules.ids")) { "modules.ids is not set" }
            .split(",")
            .filter { it.isNotEmpty() }

    private fun moduleFolders(): List<String> {
        val dir = File(requireNotNull(System.getProperty("modules.dir")) { "modules.dir is not set" })
        return dir
            .listFiles()
            .orEmpty()
            .filter { File(it, "build.gradle.kts").isFile }
            .map { it.name }
            .sorted()
    }

    @Test
    fun `a full build expects exactly the module folders`() {
        assumeTrue(fullBuild, "-PjvmOnly=true")
        assertEquals(moduleFolders(), moduleIds)
    }

    @Test
    fun `a full build finds the module of every folder on the test classpath`() {
        assumeTrue(fullBuild, "-PjvmOnly=true")
        val found = installedManifests().map { it.id }
        assertEquals(emptyList<String>(), moduleFolders() - found.toSet(), "on the classpath: $found")
    }

    @Test
    fun `a jvmOnly build expects no id and finds no module`() {
        assumeFalse(fullBuild, "full build")
        assertEquals(emptyList<String>(), moduleIds)
        assertEquals(emptyList<String>(), installedManifests().map { it.id })
    }
}
