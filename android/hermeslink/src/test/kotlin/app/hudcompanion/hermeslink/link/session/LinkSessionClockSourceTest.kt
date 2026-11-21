// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The clock rule of `link/session/` read wider than `LinkSessionSourceRulesTest`: no other way to read the date or the
 * time (the `java.time` `now(...)` family, `Date`, `Calendar`, Android's `SystemClock`) than the one frame clock.
 */
class LinkSessionClockSourceTest {
    private val sources =
        File("src/main/kotlin/app/hudcompanion/hermeslink/link/session").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `no session source reads the date or time except through the frames' clock and the nano counter`() {
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val hits =
            sources.flatMap { f ->
                f.readLines().filter { FORBIDDEN.containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" }
            }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `positive control - the pattern matches each way of reading the clock it forbids`() {
        val ways =
            listOf(
                "ZonedDateTime.now()",
                "LocalDateTime.now(zone)",
                "OffsetDateTime.now()",
                "Instant.now()",
                "val d = java.util.Date()",
                "Calendar.getInstance()",
                "SystemClock.elapsedRealtime()",
                "System.currentTimeMillis()",
            )
        assertEquals(emptyList<String>(), ways.filterNot { FORBIDDEN.containsMatchIn(it) })
    }

    private companion object {
        const val MIN_SOURCES = 5
        val FORBIDDEN = Regex("""\.now\(|\bDate\(|Calendar\.|SystemClock|currentTimeMillis""")
    }
}
