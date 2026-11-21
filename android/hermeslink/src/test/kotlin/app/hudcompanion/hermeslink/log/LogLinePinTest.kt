// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.338 source pin: every line of the scanned sources that hands text to a log port or to a helper that builds a
 * line, and every line holding a string literal whose first word is in [AppLog.WORDS], as (file name, trimmed line)
 * pairs, equals the reviewed list in `log/pinned-log-lines.txt`. An edit that appends a value to a pinned line, or a
 * new log call, turns it red until the pin is updated in review. Comment lines are skipped; `AppLog.kt` (the sink and
 * its table) is not a source. The word check: the literal that starts each line (a port call, or a helper that puts
 * its literal first) is a listed word, and every listed word starts one such literal.
 */
class LogLinePinTest {
    private val scanned: List<File> =
        File("src/main/kotlin").walk().filter { it.extension == "kt" && it.name != "AppLog.kt" }.toList() +
            listOf(
                File("../core/src/main/kotlin/app/hudcompanion/core/revoke/RevocationSequence.kt"),
                File("../protocol/src/main/kotlin/app/hudcompanion/protocol/enroll/EnrolAnswer.kt"),
                // T1.377b: the app's service and link ring lines (the debug twin of RingEvents is the writer)
                File("../app/src/main/kotlin/app/hudcompanion/service/LinkService.kt"),
                File("../app/src/main/kotlin/app/hudcompanion/service/ServiceLog.kt"),
                File("../app/src/debug/kotlin/app/hudcompanion/service/RingEvents.kt"),
            )

    private val pinned: List<String> = File("src/test/resources/log/pinned-log-lines.txt").readLines().sorted()

    private fun sources(): Map<String, String> {
        scanned.forEach { assertTrue(it.isFile, "missing $it") }
        val names = scanned.map { it.name }
        assertEquals(names.distinct(), names, "two scanned files share a name")
        return scanned.associate { it.name to it.readText() }
    }

    @Test
    fun `the scanned log sites equal the pinned list`() {
        val files = sources()
        assertTrue(files.size > 30, "scan found too few files: ${files.size}")
        assertTrue(RING_FILES.all { it in files }, "a ring-line source is not scanned")
        assertTrue(pinned.size > 60, "pin list too short: ${pinned.size}")
        assertEquals(pinned, LogSites.collect(files, AppLog.WORDS))
    }

    @Test
    fun `each line starts with a listed word and each listed word starts a pinned line`() {
        assertEquals(emptyList<String>(), LogSites.unlistedStarts(pinned, AppLog.WORDS))
        assertEquals(AppLog.WORDS, LogSites.startWords(pinned))
    }

    @Test
    fun `a payload appended to a pinned line turns the pin red`() {
        val files = sources()
        val planted = files.plant("EnrolAnswer.kt", "outcome=\$outcome\")", "outcome=\$outcome token=\$token\")")
        assertNotEquals(pinned, LogSites.collect(planted, AppLog.WORDS))
    }

    @Test
    fun `an exception message in the revocation line turns the pin red`() {
        val files = sources()
        val planted = files.plant("RevocationSequence.kt", "failed=\${it.errorType}", "failed=\${it.message}")
        assertNotEquals(pinned, LogSites.collect(planted, AppLog.WORDS))
    }

    @Test
    fun `a new log call turns the pin and the word check red`() {
        val files = sources()
        val call = "\n        log.line(\"enrol_debug code=\$code\")"
        val planted = files + ("DeviceKeys.kt" to files.getValue("DeviceKeys.kt") + call)
        val collected = LogSites.collect(planted, AppLog.WORDS)
        assertNotEquals(pinned, collected)
        assertEquals(1, LogSites.unlistedStarts(collected, AppLog.WORDS).size)
    }

    @Test
    fun `a host handed to a ring line turns the pin red`() {
        val files = sources()
        val planted = files.plant("LinkService.kt", "ringLog.serviceStop(stopCode)", "ringLog.serviceStop(host)")
        assertNotEquals(pinned, LogSites.collect(planted, AppLog.WORDS))
    }

    @Test
    fun `a new ring call in the service or a second writer turns the pin red`() {
        val files = sources()
        val call = "\n        ringLog.serviceStop(url.host)"
        val planted = files + ("LinkService.kt" to files.getValue("LinkService.kt") + call)
        assertNotEquals(pinned, LogSites.collect(planted, AppLog.WORDS))
        val writer = "\n    fun other(ring: LogRing) = ring.recordService(kind, code, token)"
        val second = files + ("RingEvents.kt" to files.getValue("RingEvents.kt") + writer)
        assertNotEquals(pinned, LogSites.collect(second, AppLog.WORDS))
    }

    @Test
    fun `a pinned word removed from the table or a dead word added turns the word check red`() {
        AppLog.WORDS.forEach { word ->
            assertTrue(LogSites.unlistedStarts(pinned, AppLog.WORDS - word).isNotEmpty(), "no line starts with $word")
        }
        assertNotEquals(AppLog.WORDS + "enrol_debug", LogSites.startWords(pinned))
    }

    private companion object {
        val RING_FILES = setOf("LinkService.kt", "ServiceLog.kt", "RingEvents.kt")
    }

    private fun Map<String, String>.plant(
        name: String,
        old: String,
        new: String,
    ): Map<String, String> {
        val text = getValue(name)
        assertTrue(old in text, "plant anchor missing in $name: $old")
        return this + (name to text.replace(old, new))
    }
}

/**
 * The collector of [LogLinePinTest]: pure text, no Kotlin parser. T1.377b: the ring lines of the app (`ringLog.*`, the
 * sink call in `ServiceLog`, the `recordService` writer of the debug twin) are sites too; they have no literal.
 */
private object LogSites {
    /** A call that hands text to a log port, or to a helper that builds a line; generic arguments allowed. */
    private val call =
        Regex(
            """(?<![A-Za-z0-9_])(log\.line|log\.code|say|ports\.log|caught|guarded|deleteLogged|wiped|terminal|""" +
                """sealedFile|ringLog\.\w+|sink\.write|recordService)(<[^(]*>)?\(""",
        )

    /**
     * The literal that starts a line: the first argument of a port call, `wiped` or `sealedFile`, the literal after
     * `log, ` of `deleteLogged` and `guarded`, the literal of `terminal`; group 4 is its first word (empty when the
     * line starts with the caller's `$word`).
     */
    private val start =
        Regex(
            """(?<![A-Za-z0-9_])((log\.line|log\.code|say|ports\.log|wiped|sealedFile)\(|""" +
                """(deleteLogged|guarded)(?:<[^(]*>)?\([^"]*\blog, |terminal\([^"]*)"([^"\s$]*)""",
        )

    /** The text after a quote up to a space, a quote or a template: the first word of a literal. */
    private val literal = Regex(""""([^"\s$]+)""")

    private fun isComment(trimmed: String) =
        trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")

    private fun firstWords(line: String): List<String> = literal.findAll(line).map { it.groupValues[1] }.toList()

    /** Every site as `<file name>: <trimmed line>`, sorted. */
    fun collect(
        files: Map<String, String>,
        words: Set<String>,
    ): List<String> =
        files
            .flatMap { (name, text) ->
                text
                    .lines()
                    .map { it.trim() }
                    .filterNot { isComment(it) }
                    .filter { call.containsMatchIn(it) || firstWords(it).any { w -> w in words } }
                    .map { "$name: $it" }
            }.sorted()

    private fun starts(site: String): List<String> = start.findAll(site).map { it.groupValues[4] }.toList()

    /** Sites with a line-start literal whose first word is not in [words]. */
    fun unlistedStarts(
        sites: List<String>,
        words: Set<String>,
    ): List<String> = sites.filter { site -> starts(site).any { it.isNotEmpty() && it !in words } }

    /** The first words of every line-start literal of [sites]. */
    fun startWords(sites: List<String>): Set<String> = sites.flatMap { starts(it) }.filter { it.isNotEmpty() }.toSet()
}
