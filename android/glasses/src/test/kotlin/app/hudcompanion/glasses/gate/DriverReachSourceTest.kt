// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Who can reach the driver, and so the open image row: only `:glasses` depends on the vendored driver project, no
 * other build file of the Android tree names it, and the glasses module's own main code takes raw bytes nowhere
 * outside the gate except in the one named signature of the public `NativeAiLink` (T1.443).
 */
class DriverReachSourceTest {
    private val androidRoot: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }

    private fun buildFiles(): List<File> =
        androidRoot
            .walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.name == "build.gradle.kts" }
            .toList()

    private fun rel(file: File) = file.relativeTo(androidRoot).invariantSeparatorsPath

    @Test
    fun `only the glasses module declares a dependency on the vendored driver project`() {
        val files = buildFiles()
        assertTrue(files.size > 8, "the scan saw ${files.map(::rel)}")
        val dependency = Regex("""project\(\s*":third_party:g2-driver"\s*\)""")
        val naming = files.filter { dependency.containsMatchIn(it.readText()) }.map(::rel).sorted()
        assertEquals(listOf("glasses/build.gradle.kts"), naming)
    }

    @Test
    fun `no feature module under modules depends on the glasses module or the driver`() {
        val moduleFiles = buildFiles().filter { rel(it).startsWith("modules/") }
        for (file in moduleFiles) {
            val text = file.readText()
            assertTrue(!Regex(""":glasses|g2-driver|g2driver""").containsMatchIn(text), rel(file))
        }
    }

    /**
     * The one named exception to "bytes only in the gate package" (T1.443, plan C2): the public `NativeAiLink` carries
     * the `0x07` frames and the mic packets in its signature. Its implementation, its fake and the driver binding sit
     * in `gate/`. Any other file that names a byte array, an image or a stream fails; this list is not widened.
     */
    private val namedRows = setOf("port/NativeAiLink.kt")

    /** The files (paths relative to [root]) outside a `gate` directory that name a byte array, image or stream. */
    private fun outsideGate(
        root: File,
        files: List<File>,
    ): Set<String> =
        files
            .filter { Regex("ByteArray|Bitmap|InputStream").containsMatchIn(it.readText()) }
            .filter { it.parentFile.name != "gate" }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()

    @Test
    fun `the glasses module main code holds raw byte arrays only in the gate package and the named NativeAiLink row`() {
        val root = File(androidRoot, "glasses/src/main/kotlin/app/hudcompanion/glasses")
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(files.size > 8, "the scan saw ${files.map { it.name }}")
        assertTrue(files.any { it.parentFile.name == "gate" && "ByteArray" in it.readText() }, "no gate file seen")
        assertEquals(namedRows, outsideGate(root, files))
    }

    @Test
    fun `the detector sees a byte array in a file of any other package, only the named row is let through`(
        @TempDir dir: File,
    ) {
        fun write(path: String): File =
            File(dir, path).apply { parentFile.mkdirs() }.also { it.writeText("val a: ByteArray") }
        val names = listOf("gate/A.kt", "port/NativeAiLink.kt", "port/Other.kt", "text/TextDriver.kt")
        val seen = outsideGate(dir, names.map(::write))
        assertEquals(setOf("port/NativeAiLink.kt", "port/Other.kt", "text/TextDriver.kt"), seen)
        assertEquals(setOf("port/Other.kt", "text/TextDriver.kt"), seen - namedRows)
    }
}
