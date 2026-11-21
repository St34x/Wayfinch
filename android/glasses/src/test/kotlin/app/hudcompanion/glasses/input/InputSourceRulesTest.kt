// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.input

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SAT-R1-R-04 and the code half of SAT-R1-R-01: the decoder (`port/EventMapping.kt`) and the router package reach no
 * writer, gate, driver hook or link, and no gesture is read from log text. Comments are stripped, strings are kept.
 */
class InputSourceRulesTest {
    private val main =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
            .resolve("glasses/src/main/kotlin/app/hudcompanion/glasses")
    private val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
    private val forbidden =
        listOf(
            "FrameGuard",
            "DriverHooks",
            "g2driver",
            ".gate",
            "G2GlassesText",
            "pageDriver",
            "TextDriver",
            "connect",
            "sendTo",
            "Bridge",
            "unknown event type",
            ".log(",
            "Regex",
            "contains(",
            ".find(",
        )

    private fun decoderFiles(): List<File> {
        val input = main.resolve("input").listFiles().orEmpty()
        return input.filter { it.extension == "kt" } + main.resolve("port/EventMapping.kt")
    }

    private fun violations(files: List<File>): List<String> =
        files.flatMap { file ->
            val code = comments.replace(file.readText(), "")
            forbidden.filter { it in code }.map { "${file.name}: $it" }
        }

    @Test
    fun `the decoder and the router name no writer, gate, hook, link or log text`() {
        val files = decoderFiles()
        assertTrue(files.size >= 3 && files.all { it.isFile }, "$files")
        assertEquals(emptyList<String>(), violations(files))
    }

    @Test
    fun `control - the rule finds a gate reference and a log matcher`() {
        val planted = File.createTempFile("planted", ".kt")
        planted.writeText("import app.hudcompanion.glasses.gate.FrameGuard\nval x = line.contains(\"1=9\")\n")
        val found = violations(listOf(planted)).map { it.substringAfter(": ") }
        assertEquals(listOf("FrameGuard", ".gate", "contains("), found)
        planted.delete()
    }
}
