// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source checks over the link main sources: what the log may interpolate (`link/session/`), that no string anywhere
 * under `link/` prints a plan or a request (OkHttp's `Request.toString()` prints the token), and that `link/session/`
 * reads the wall clock once, for the frames' `ts`, and constructs no `LinkStates`.
 */
class LinkSessionSourceRulesTest {
    private val link = File("src/main/kotlin/app/hudcompanion/hermeslink/link")
    private val sources = File(link, "session").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `a log line interpolates only status codes, close codes and fixed words`() {
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val literals =
            sources.flatMap { f ->
                LOG_LITERAL
                    .findAll(f.readText())
                    .map { "${f.name}: ${it.value}" }
                    .toList()
            }
        assertTrue(literals.size >= MIN_LITERALS, "positive control: $literals")
        val interpolated =
            literals
                .flatMap { INTERPOLATION.findAll(it).map { m -> m.value }.toList() }
                .toSet()
        assertEquals(emptySet<String>(), interpolated - ALLOWED, "an interpolation outside the allow-list")
    }

    @Test
    fun `no string literal under link interpolates a plan or a request`() {
        val all = link.walk().filter { it.extension == "kt" }.toList()
        assertTrue(all.size >= MIN_LINK_SOURCES, "scan found ${all.size} files")
        val literals = all.flatMap { f -> STRING.findAll(f.readText()).map { "${f.name}: ${it.value}" }.toList() }
        assertTrue(literals.size >= MIN_LINK_LITERALS, "positive control: ${literals.size} literals")
        assertEquals(emptyList<String>(), literals.filter { PLAN_OR_REQUEST.containsMatchIn(it) })
    }

    @Test
    fun `the session reads the wall clock once, for the frames, and constructs no LinkStates`() {
        val text = sources.joinToString("\n") { it.readText() }
        assertTrue("monotonicClock" in text, "positive control")
        val hits =
            sources.flatMap { f ->
                f.readLines().filter { line -> CLOCKS.any { it in line } }.map { "${f.name}: ${it.trim()}" }
            }
        assertEquals(listOf(FRAMES_CLOCK), hits)
    }

    private companion object {
        const val MIN_SOURCES = 5
        const val MIN_LITERALS = 8
        const val MIN_LINK_SOURCES = 12
        const val MIN_LINK_LITERALS = 20
        const val FRAMES_CLOCK = "SessionFrames.kt: private val clock: Clock = Clock.systemUTC(),"
        val CLOCKS = listOf("Instant.now", "Instant::now", "Clock.system", "System.currentTimeMillis", "LinkStates(")
        val LOG_LITERAL = Regex(""""link: [^"]*"""")
        val STRING = Regex(""""(?:[^"\\\n]|\\.)*"""")
        val PLAN_OR_REQUEST = Regex("""\$\{?(plan|request)""")
        val INTERPOLATION = Regex("""\$\{[^}]*}|\$[a-zA-Z]+""")
        val ALLOWED = setOf("\$code", "\${response.code}", "\${step.reason.word}", "\$refusal", "\${event.status}")
    }
}
