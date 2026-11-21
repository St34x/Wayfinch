// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.376a R3-3 (source rule): the only code that can replace the current identity is the swap of an enrolment that
 * returned success. In the `:hermeslink` and `:app` main sources, the swap is built and committed and
 * `DeviceKeys.install` is called only in `EnrolResult.kt` (the handling of an issued answer), the interrupted swap
 * is resumed only from `EnrolAttempt.kt` (the start-up check), and its stores are built only in `EnrolEntry.kt`. So
 * no receiver, network callback, deep link, notification or other component reaches them.
 */
class ReEnrolWipeOnlyOnSuccessRuleTest {
    private val sources =
        listOf(File("src/main"), File("../app/src/main")).flatMap { root ->
            root.walk().filter { it.extension == "kt" }.toList()
        }

    @Test
    fun `only the success handling commits a swap, only the start-up check resumes one`() {
        assertTrue(sources.any { it.name == "EnrolResult.kt" }, "EnrolResult.kt not scanned")
        assertTrue(sources.any { it.path.startsWith("../app/") }, "no :app source scanned")
        assertEquals(emptyList<String>(), hits(sources.associate { it.path to it.readLines() }))
    }

    @Test
    fun `the rule finds a swap commit planted in an app receiver`() {
        val planted =
            mapOf(
                "../app/src/main/kotlin/app/hudcompanion/service/Planted.kt" to
                    listOf("class Planted {", "    fun onReceive() = swap.commit(NewIdentity(a, c, t, r))", "}"),
            )
        assertEquals(1, hits(planted).size, hits(planted).toString())
    }

    @Test
    fun `the rule finds a resume or an install planted outside their files`() {
        val planted =
            mapOf(
                "src/main/kotlin/app/hudcompanion/hermeslink/link/Planted.kt" to
                    listOf("    handler.resumeSwap()", "    keys.install(alias, der)", "    StagedStores(a, b)"),
            )
        assertEquals(3, hits(planted).size, hits(planted).toString())
    }

    private companion object {
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")

        /** Each call and the one file it may appear in. */
        val RULES =
            listOf(
                Regex("""\bIdentitySwap\(""") to "EnrolResult.kt",
                Regex("""\.commit\(NewIdentity\(|\bswapped\(""") to "EnrolResult.kt",
                Regex("""\.install\(""") to "EnrolResult.kt",
                Regex("""\bresumeSwap\(""") to "EnrolAttempt.kt",
                Regex("""\b(StagedStores|PrefsSwapRecord)\(""") to "EnrolEntry.kt",
            )

        /** Files that declare the calls (definitions, not uses). */
        val DECLARING = setOf("IdentitySwap.kt", "SwapStores.kt", "DeviceKeys.kt")

        fun hits(files: Map<String, List<String>>): List<String> =
            files.filterKeys { File(it).name !in DECLARING }.flatMap { (path, lines) ->
                val name = File(path).name
                lines
                    .filterNot { COMMENT.matches(it) || "fun resumeSwap(" in it || "fun swapped(" in it }
                    .flatMap { line ->
                        RULES
                            .filter { (call, home) ->
                                name != home && call.containsMatchIn(line)
                            }.map { "$path: ${line.trim()}" }
                    }
            }
    }
}
