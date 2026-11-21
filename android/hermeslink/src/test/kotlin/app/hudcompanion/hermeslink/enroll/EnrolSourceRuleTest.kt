// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source rule over every file under `enroll/` (T1.23e "A new link after a re-enrolment"): the result handling never
 * names the link's state holder, the link facade or a reset, so it cannot revive a `REVOKED` link; the owner of the
 * link builds a new one after `Stored`.
 */
class EnrolSourceRuleTest {
    private val sources =
        File("src/main/kotlin/app/hudcompanion/hermeslink/enroll").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `no enroll file names LinkStates, HermesLink, the link state package or a reset`() {
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val hits =
            sources.flatMap { file ->
                file.readLines().filterNot { COMMENT.matches(it) }.filter { NAMES.containsMatchIn(it) }.map {
                    "${file.name}: ${it.trim()}"
                }
            }
        assertEquals(emptyList<String>(), hits)
    }

    private companion object {
        const val MIN_SOURCES = 6
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val NAMES = Regex("""\b(LinkStates|HermesLink|LinkState)\b|\blink\.state\b|\breset\w*\s*\(""")
    }
}
