// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Source rules over every `src/main` tree under `android/`: the one gate assignment (V3) and the driver bindings. */
class GateInstallSourceTest {
    private val androidRoot: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
    private val assignment = Regex("""\bDriverHooks\s*\.\s*gate\s*=(?!=)""")
    private val bareAssignment = Regex("""\bgate\s*=(?!=)""")
    private val g2Path = "third_party/g2-driver/src/main/kotlin/app/hudcompanion/g2driver/sgcs/G2.kt"

    /** Every Kotlin file of a `src/main` tree under `android/` (not `build/`), comments removed, by relative path. */
    private fun mainSources(): Map<String, String> =
        androidRoot
            .walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
            .associate { it.relativeTo(androidRoot).invariantSeparatorsPath to stripComments(it.readText()) }

    private fun stripComments(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")

    /** The files that assign the gate: `DriverHooks.gate = ...`, or a bare `gate = ...` in a file naming the hooks. */
    private fun assigners(sources: Map<String, String>): List<String> =
        sources
            .filter { (path, text) ->
                val hooksFile = path.endsWith("g2driver/DriverHooks.kt")
                val bare = !hooksFile && "DriverHooks" in text && bareAssignment.containsMatchIn(text)
                assignment.containsMatchIn(text) || bare
            }.keys
            .toList()

    @Test
    fun `V3 - exactly one DriverHooks gate assignment in main code, in G2GlassesText, before the driver is built`() {
        val sources = mainSources()
        assertTrue(sources.size > 10 && g2Path in sources, "the scan saw only ${sources.keys}")
        val adapter = "glasses/src/main/kotlin/app/hudcompanion/glasses/text/G2GlassesText.kt"
        assertEquals(listOf(adapter), assigners(sources))
        val text = sources.getValue(adapter)
        assertEquals(1, assignment.findAll(text).count())
        val at = checkNotNull(assignment.find(text)).range.first
        assertTrue(text.lastIndexOf("FrameGuard()", at) in 0 until at, "the gate installs a FrameGuard")
        assertTrue(at < text.indexOf("driverFactory()"), "the gate is assigned after the driver is built")
        assertEquals(1, Regex("""driverFactory\(\)""").findAll(text).count())
    }

    @Test
    fun `V3 - the detector finds a second assignment, aliased or not, and ignores comparisons and comments`() {
        val allowAll = "DriverHooks.gate = DriverHooks.FrameGate { _, _ -> true }"
        val comparison = "if (DriverHooks.gate == other) {}"
        assertEquals(listOf("a.kt"), assigners(mapOf("a.kt" to allowAll, "b.kt" to comparison)))
        assertEquals(listOf("a.kt"), assigners(mapOf("a.kt" to "with(DriverHooks) { gate = x }")))
        assertEquals(emptyList<String>(), assigners(mapOf("a.kt" to stripComments("// $allowAll\n/* $allowAll */"))))
    }

    @Test
    fun `the driver bindings the adapter relies on exist in the driver source, and all four connect sites pass them`() {
        val driver = File(androidRoot, g2Path).readText()
        listOf(
            G2GlassesText.READY,
            G2GlassesText.DISCONNECTED,
            "private val leftGattCallback",
            "private val rightGattCallback",
            "\"G2Prefs\"",
            "\"g2_leftGlassAddress\"",
            "\"g2_rightGlassAddress\"",
            "fun stopScan()",
            "private fun sendEvenAICommand(payload: ByteArray)",
        ).forEach { assertTrue(it in driver, "driver source lacks $it") }
        val sites = Regex("""GattConnect\.connect\(""").findAll(driver).count()
        val own = Regex("""GattConnect\.connect\([^()]*,\s*(?:left|right)GattCallback\)""").findAll(driver).count()
        assertEquals(4, sites)
        assertEquals(sites, own, "a connect site passes a callback that is not one of the two fields")
    }

    @Test
    fun `the hand-over sets the driver field before it publishes the adapter, both under the one lock`() {
        val text = mainSources().getValue("glasses/src/main/kotlin/app/hudcompanion/glasses/text/G2GlassesText.kt")
        val handOver =
            Regex(
                """synchronized\(HAND_OVER\) \{\s*current\?\.release\(\)\s*installGate\(\)\s*""" +
                    """installNativeAi\(\)\s*""" +
                    """DriverHooks\.linkClosed = true\s*driver = driverFactory\(\)\s*""" +
                    """DriverHooks\.listener = hooks\s*current = this\s*}""",
            )
        assertEquals(1, handOver.findAll(text).count(), "security gate r3 S2: `current` before the driver field")
        assertEquals(1, Regex("""\bcurrent = this\b""").findAll(text).count())
    }

    /**
     * The `val`/`var` members of the class body (four-space indent) declared below its first `init` block, up to the
     * end of the class (`}` at column 0): companion members, nested classes and top-level code do not count.
     */
    private fun propertiesBelowInit(text: String): List<String> {
        val init = Regex("""\n {4}init \{""").find(text) ?: return emptyList()
        val end = text.indexOf("\n}", init.range.last).let { if (it < 0) text.length else it }
        val modifiers = """(?:(?:private|internal|public|protected|override|lateinit|const)\s+)*"""
        val member = Regex("""^ {4}$modifiers(?:val|var)\s""")
        val scanned = text.substring(init.range.first, end)
        return scanned.lines().filter { member.containsMatchIn(it) }
    }

    @Test
    fun `no property of the adapter is declared below its init block, so init never reads an unset field`() {
        val text = mainSources().getValue("glasses/src/main/kotlin/app/hudcompanion/glasses/text/G2GlassesText.kt")
        assertTrue("\n    init {" in text, "the adapter has no init block")
        assertEquals(emptyList<String>(), propertiesBelowInit(text))
    }

    @Test
    fun `the init-order check finds a property below init and ignores the companion and top-level code`() {
        val head = "class X {\n    private val a = 1\n\n    init {\n        a\n    }\n"
        val tail = "\n    companion object {\n        val c = 3\n    }\n}\n\nval top = 4\n"
        assertEquals(listOf("    private val b = 2"), propertiesBelowInit(head + "\n    private val b = 2\n" + tail))
        assertEquals(emptyList<String>(), propertiesBelowInit(head + tail))
    }
}
