// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

/** Nothing of the upstream project came along except the five listed files, its LICENSE and the logged shims. */
class VendoredScopeTest {
    private val prefix = "com." + "mentra" + ".bluetoothsdk" // built at run time: this file never holds the literal
    private val src = "src/main/kotlin/app/hudcompanion/g2driver"
    private val upstreamDerived =
        setOf(
            "$src/sgcs/G2.kt",
            "$src/utils/G2Text.kt",
            "$src/sgcs/G2SerialResolution.kt",
            "$src/sgcs/EvenFileService.kt",
            "$src/sgcs/EvenNotificationProtocol.kt",
        )
    private val fixed = setOf("LICENSE", "UPSTREAM.md", "build.gradle.kts", "gradle.lockfile", "lint-baseline.xml")

    private val startDir = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
    private val moduleDir: File =
        generateSequence(startDir) { it.parentFile }
            .first { File(it, "UPSTREAM.md").isFile && File(it, "build.gradle.kts").isFile }

    /** Shim paths: first-column code spans of the table under "## Host shims" in UPSTREAM.md. */
    private fun listedShims(upstreamMd: File): Set<String> {
        val lines = upstreamMd.readLines()
        val start = lines.indexOfFirst { it.trim() == "## Host shims" }
        require(start >= 0) { "UPSTREAM.md has no '## Host shims' section" }
        return lines
            .drop(start + 1)
            .takeWhile { !it.startsWith("## ") }
            .mapNotNull { Regex("^\\|\\s*`([^`]+\\.kt)`\\s*\\|").find(it)?.groupValues?.get(1) }
            .toSet()
    }

    private fun moduleFiles(dir: File): Set<String> =
        dir
            .walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(dir).invariantSeparatorsPath }
            .filter { path -> listOf("build/", "src/test/", "src/androidTest/").none { path.startsWith(it) } }
            .toSet()

    private fun unexpected(dir: File): Set<String> =
        moduleFiles(dir) - (fixed + upstreamDerived + listedShims(File(dir, "UPSTREAM.md")))

    private fun missing(dir: File): Set<String> =
        (fixed + upstreamDerived + listedShims(File(dir, "UPSTREAM.md"))) - moduleFiles(dir)

    private val skipDirs = setOf("build", ".gradle", ".git", ".kotlin", ".idea")

    /** Files below [androidDir], except UPSTREAM.md and LICENSE of the driver, that contain the upstream prefix. */
    private fun withPrefix(androidDir: File): List<String> =
        androidDir
            .walkTopDown()
            .onEnter { it.name !in skipDirs }
            .filter { it.isFile }
            .map { it.relativeTo(androidDir).invariantSeparatorsPath }
            .filter { it != "third_party/g2-driver/UPSTREAM.md" && it != "third_party/g2-driver/LICENSE" }
            .filter { String(File(androidDir, it).readBytes(), Charsets.ISO_8859_1).contains(prefix) }
            .toList()

    @Test
    fun `the module holds exactly the listed files`() {
        assertEquals(emptySet<String>(), unexpected(moduleDir))
        assertEquals(emptySet<String>(), missing(moduleDir))
        assertTrue(upstreamDerived.all { File(moduleDir, it).isFile })
        assertTrue(listedShims(File(moduleDir, "UPSTREAM.md")).size >= 7)
    }

    @Test
    fun `no file of the android tree outside UPSTREAM and LICENSE names the upstream package`() {
        assertEquals(emptyList<String>(), withPrefix(checkNotNull(moduleDir.parentFile?.parentFile)))
    }

    @Test
    fun `a planted extra file in the module is found`(
        @TempDir tmp: File,
    ) {
        moduleFiles(moduleDir).forEach { rel ->
            File(tmp, rel).also { checkNotNull(it.parentFile).mkdirs() }.writeBytes(File(moduleDir, rel).readBytes())
        }
        assertEquals(emptySet<String>(), unexpected(tmp))
        File(tmp, "$src/sgcs/PlantedExtra.kt").writeText("// planted\n")
        File(tmp, "src/main/AndroidManifest.xml").writeText("<manifest/>\n")
        assertEquals(setOf("$src/sgcs/PlantedExtra.kt", "src/main/AndroidManifest.xml"), unexpected(tmp))
        File(tmp, "$src/sgcs/FileShims.kt").delete()
        assertEquals(setOf("$src/sgcs/FileShims.kt"), missing(tmp))
    }

    @Test
    fun `a planted upstream package prefix is found, the two exempt files are not`(
        @TempDir tmp: File,
    ) {
        val driver = File(tmp, "third_party/g2-driver").also { it.mkdirs() }
        File(driver, "UPSTREAM.md").writeText("maps $prefix to ours\n")
        File(driver, "LICENSE").writeText("$prefix\n")
        File(tmp, "build").mkdirs()
        File(tmp, "build/ignored.txt").writeText(prefix)
        assertEquals(emptyList<String>(), withPrefix(tmp))
        File(tmp, "app/src").mkdirs()
        File(tmp, "app/src/Planted.kt").writeText("import $prefix.Bridge\n")
        Files.write(File(driver, "Other.kt").toPath(), "x $prefix.sgcs.G2".toByteArray())
        assertEquals(listOf("app/src/Planted.kt", "third_party/g2-driver/Other.kt"), withPrefix(tmp).sorted())
    }

    /** The files named by the `<location file="...">` entries of a lint baseline. */
    private fun baselineFiles(xml: String): Set<String> =
        Regex("<location\\s+file=\"([^\"]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()

    @Test
    fun `the lint baseline names only vendored upstream files, never a shim`() {
        val found = baselineFiles(File(moduleDir, "lint-baseline.xml").readText())
        assertTrue(found.isNotEmpty()) // an empty or unreadable baseline would hide nothing and prove nothing
        assertEquals(emptySet<String>(), found - upstreamDerived)
    }

    @Test
    fun `a planted baseline entry for a shim file is found`() {
        val entry = "<issue id=\"MissingPermission\">\n<location\n    file=\"%s\"\n    line=\"27\"/></issue>\n"
        assertEquals(emptySet<String>(), baselineFiles(entry.format("$src/sgcs/G2.kt")) - upstreamDerived)
        assertEquals(setOf("$src/Bridge.kt"), baselineFiles(entry.format("$src/Bridge.kt")) - upstreamDerived)
    }
}
