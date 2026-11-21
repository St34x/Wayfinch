// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.23k0 "No intent or context selects the graph" (SEC I-2): in the `:hermeslink` and `:app` main sources only
 * `EnrolEntry.kt` builds a gate, a marker, an attempt, the revoke wiring, the identity stores or the device keys (a
 * class declaration and the one `EnrolStartupGate.PROCESS` do not count), and no manifest names `android:process`.
 */
class EnrolEntrySourceRuleTest {
    private val sources =
        listOf(File("src/main"), File("../app/src/main")).flatMap { root ->
            root.walk().filter { it.extension == "kt" }.toList()
        }

    @Test
    fun `only EnrolEntry builds the enrolment graph`() {
        assertTrue(sources.any { it.name == "EnrolEntry.kt" }, "EnrolEntry.kt not scanned")
        assertTrue(sources.any { it.path.startsWith("../app/") }, "no :app source scanned")
        assertEquals(emptyList<String>(), hits(sources.associate { it.path to it.readLines() }))
    }

    @Test
    fun `no manifest of the build runs a component in another process`() {
        val manifests =
            File("..")
                .canonicalFile
                .walk()
                .onEnter { it.name != "build" && !it.name.startsWith(".") }
                .filter { it.name == "AndroidManifest.xml" }
                .toList()
        assertTrue(manifests.size >= MIN_MANIFESTS, "manifests found: $manifests")
        assertEquals(emptyList<String>(), manifests.filter { "android:process" in it.readText() }.map { it.path })
    }

    @Test
    fun `the rule finds a second RevokeWiring in an app file (in-test plant)`() {
        val planted =
            mapOf(
                "../app/src/main/kotlin/app/hudcompanion/sat/Planted.kt" to
                    listOf("internal class Planted(", "    val revoke = RevokeWiring(prefs, tokens, log)"),
            )
        assertEquals(1, hits(planted).size, hits(planted).toString())
    }

    private companion object {
        const val MIN_MANIFESTS = 2
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val ALLOWED = Regex("""\s*val PROCESS: EnrolStartupGate = EnrolStartupGate\(\)""")
        const val NAMES = "EnrolStartupGate|EnrolMarker|EnrolAttempt|RevokeWiring|IdentityStores|DeviceKeys"
        val BUILDS = Regex("""(?<!class )\b($NAMES)\(""")

        fun hits(files: Map<String, List<String>>): List<String> =
            files.filterKeys { File(it).name != "EnrolEntry.kt" }.flatMap { (path, lines) ->
                lines
                    .filterNot { COMMENT.matches(it) || ALLOWED.matches(it) }
                    .filter { BUILDS.containsMatchIn(it) }
                    .map { "$path: ${it.trim()}" }
            }
    }
}
