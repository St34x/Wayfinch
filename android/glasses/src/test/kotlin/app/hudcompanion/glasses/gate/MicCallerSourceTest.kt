// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * QA rule for T1.366: with the row `0xE0:15` open on `main`, nothing outside the vendored driver may call the
 * driver's mic switch (`setMicEnabled`, `restartMic`, the frame builder `audioControlMessage`) or write the driver's
 * mic intent. Until the capture class of T1.27a lands this is the only thing between the open row and a mic that
 * opens with no gesture and no cue. Source rule over every non-test source set under `android/`; comments are
 * stripped (the page driver names the methods in KDoc), strings are kept (a reflective call by name is caught).
 * The expected list of callers is empty; T1.27a adds its capture class to it.
 */
class MicCallerSourceTest {
    private val androidRoot: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
    private val names = listOf("setMicEnabled", "restartMic", "audioControlMessage")
    private val call = Regex("""(?<![A-Za-z0-9_])(?:${names.joinToString("|")})(?![A-Za-z0-9_])""")
    private val intentWrite = Regex("""DeviceStore\s*\.\s*apply\s*\(""")
    private val driverMain = "third_party/g2-driver/src/main/"
    private val testSets = listOf("/src/test/", "/src/androidTest/", "/src/testFixtures/")
    private val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")

    private fun sources(): Map<String, String> =
        androidRoot
            .walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .map { it.relativeTo(androidRoot).invariantSeparatorsPath to it }
            .filter { (path, _) -> testSets.none { "/$path".contains(it) } }
            .associate { (path, file) -> path to file.readText() }

    private fun code(text: String): String = comments.replace(text, "")

    private fun callers(sources: Map<String, String>): List<String> =
        sources
            .filter { (path, _) -> !path.startsWith(driverMain) }
            .filter { (_, text) -> call.containsMatchIn(code(text)) }
            .keys
            .sorted()

    private fun intentWriters(sources: Map<String, String>): List<String> =
        sources
            .filter { (path, _) -> !path.startsWith(driverMain) }
            .filter { (_, text) -> code(text).let { it.contains("micEnabled") && intentWrite.containsMatchIn(it) } }
            .keys
            .sorted()

    @Test
    fun `no source outside the vendored driver calls the mic switch or builds the mic frame`() {
        val all = sources()
        assertTrue(all.size > 100, "the scan saw only ${all.size} files")
        assertTrue(all.keys.any { it.startsWith(driverMain) && "G2.kt" in it }, "the driver source was not scanned")
        assertEquals(emptyList<String>(), callers(all))
    }

    @Test
    fun `no source outside the vendored driver writes the driver's mic intent`() {
        assertEquals(emptyList<String>(), intentWriters(sources()))
    }

    @Test
    fun `the rule sees a planted caller, a planted intent write and a reflective call, and skips comments`() {
        val planted =
            mapOf(
                "glasses/src/main/kotlin/A.kt" to "fun f(g: G2) { g.setMicEnabled(true) }",
                "glasses/src/main/kotlin/B.kt" to "val m = g::class.java.getMethod(\"restartMic\")",
                "glasses/src/main/kotlin/C.kt" to "fun f() { DeviceStore.apply(\"glasses\", \"micEnabled\", true) }",
                "glasses/src/main/kotlin/D.kt" to "/** setMicEnabled */ // restartMic\nval x = 1",
                "third_party/g2-driver/src/main/kotlin/G2.kt" to "fun setMicEnabled() {}",
                "glasses/src/main/kotlin/E.kt" to "fun restartMicIfAlreadyEnabled() {}",
            )
        assertEquals(listOf("glasses/src/main/kotlin/A.kt", "glasses/src/main/kotlin/B.kt"), callers(planted))
        assertEquals(listOf("glasses/src/main/kotlin/C.kt"), intentWriters(planted))
    }
}
