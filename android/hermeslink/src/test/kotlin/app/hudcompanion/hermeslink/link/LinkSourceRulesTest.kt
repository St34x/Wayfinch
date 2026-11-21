// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Source rules over every file under `link/` (T1.24h): one monotonic clock, no Unconfined collector. */
class LinkSourceRulesTest {
    private val sources =
        File("src/main/kotlin/app/hudcompanion/hermeslink/link").walk().filter { it.extension == "kt" }.toList()

    private fun code(file: File) = file.readLines().filterNot { COMMENT.matches(it) }

    @Test
    fun `every LinkStates and ReconnectBackoff call passes the facade's one monotonic clock and no Instant now`() {
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val calls =
            sources.flatMap { f ->
                code(f).filter { CALL.containsMatchIn(it) && "class " !in it }.map {
                    f.name to
                        it
                }
            }
        assertEquals(listOf("HermesLink.kt" to 2), calls.groupBy { it.first }.map { (n, c) -> n to c.size })
        assertTrue(calls.all { (_, line) -> "clock" in line }, calls.toString())
        val clocks = code(sources.single { it.name == "HermesLink.kt" }).count { "monotonicClock(" in it }
        assertEquals(1, clocks, "one monotonicClock value")
        val nows = sources.flatMap { f -> code(f).filter { NOW.containsMatchIn(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), nows)
    }

    @Test
    fun `no collector runs on Dispatchers Unconfined - the one hit is LinkTiming's guard`() {
        val hits = sources.flatMap { f -> code(f).filter { "Unconfined" in it }.map { "${f.name}: ${it.trim()}" } }
        assertEquals(listOf("LinkTypes.kt: $GUARD"), hits.map { it.substringBefore(" {") })
    }

    private companion object {
        const val MIN_SOURCES = 15
        const val GUARD = "require(dispatcher !== Dispatchers.Unconfined)"
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val CALL = Regex("""\b(LinkStates|ReconnectBackoff)\(""")
        val NOW = Regex("""Instant(::|\.)now""")
    }
}
