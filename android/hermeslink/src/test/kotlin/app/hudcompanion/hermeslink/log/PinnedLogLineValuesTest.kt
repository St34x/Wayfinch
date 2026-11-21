// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * What a reviewed log line may interpolate: a closed set (type names, enum names, ordinals, counts, status and close
 * codes, booleans, literal words handed in by the caller). A value read from an exception message, a cause, a URL part,
 * a credential or an identifier is never one of them, so no pinned line may interpolate such a read, and an exception
 * is only ever reduced to its type name.
 */
class PinnedLogLineValuesTest {
    private val pinned: List<String> = File("src/test/resources/log/pinned-log-lines.txt").readLines()

    private val placeholder = Regex("""\$\{[^}]*}|\$[A-Za-z_]\w*""")

    private val riskyRead =
        Regex(
            """\.(message|localizedMessage|cause|stackTrace|suppressed|host|hostName|path|query|userInfo|""" +
                """encoded\w*|publicKey|certificate\w*|subject\w*|fingerprint\w*|alias|deviceId|token|otp|body|""" +
                """toString)\b""",
        )

    private val riskyName =
        Regex(
            """^\$\{?(e|ex|t|th|err|error|cause|throwable|exception|token|otp|pem|pin|pins|cert|host|url|uri|""" +
                """payload|body|message|text|alias)}?$""",
        )

    private fun risky(line: String): List<String> =
        placeholder
            .findAll(line)
            .map { it.value }
            .filter { riskyRead.containsMatchIn(it) || riskyName.matches(it) }
            .toList()

    @Test
    fun `no pinned line interpolates a message, cause, address part, credential or identifier`() {
        assertTrue(pinned.size > 60, "pin list not read: ${pinned.size}")
        assertEquals(emptyList<String>(), pinned.filter { risky(it).isNotEmpty() })
        assertTrue(pinned.sumOf { placeholder.findAll(it).count() } > 30, "no placeholders found")
    }

    @Test
    fun `the detector flags each planted risky interpolation`() {
        val plants =
            listOf(
                "log.code(\"enrol_send failed error=\${e.message}\")",
                "log.code(\"enrol_send failed error=\${e.localizedMessage}\")",
                "log.line(\"identity install error=\$e\")",
                "log.line(\"identity install error=\${e}\")",
                "log.line(\"identity install cause=\${e.cause}\")",
                "log.code(\"enrol_answer token=\$token\")",
                "log.code(\"enrol_send host=\${url.host}\")",
                "log.code(\"enrol_prepare pin=\$pin\")",
                "log.code(\"enrol_answer otp=\${payload.otp}\")",
                "log.line(\"identity key alias=\${key.alias}\")",
                "log.line(\"link: closed \$text\")",
                "log.line(\"identity install \${thing.toString()}\")",
            )
        plants.forEach { assertTrue(risky(it).isNotEmpty(), "planted line passed: $it") }
        assertEquals(emptyList<String>(), risky("log.line(\"identity install error=\${typeName(e)} step=\$step\")"))
    }

    /** T1.377b: the ring lines (`ringLog.*`, the sink call, the `recordService` writer) and their one argument. */
    private val ringCall = Regex("""(ringLog\.\w+|sink\.write|recordService)\(([^()]*(?:\([^()]*\))?[^()]*)\)""")
    private val ringStart = Regex("""ringLog\.\w+\(|sink\.write\(|recordService\(""")
    private val ringArgs = setOf("startCodeOf(intent != null, action)", "stopCode", "it", "kind, code, at")

    /** The arguments of the ring calls in [line] that are not a reviewed one; an unparseable shape counts as one. */
    private fun ringStrangers(line: String): List<String> {
        val args = ringCall.findAll(line).map { it.groupValues[2] }.toList()
        val unparsed = if (args.size == ringStart.findAll(line).count()) emptyList() else listOf("<unparsed>")
        return args.filterNot { it in ringArgs } + unparsed
    }

    @Test
    fun `a ring line hands over only an enum code, the link change or the three numbers`() {
        val ring = pinned.filter { ringStart.containsMatchIn(it) }
        assertEquals(5, ring.size, "ring lines: $ring")
        assertEquals(emptyList<String>(), ring.flatMap { ringStrangers(it) })
    }

    @Test
    fun `the ring check flags each planted argument`() {
        val plants =
            listOf(
                "ringLog.serviceStop(host)",
                "ringLog.link(it.host)",
                "ringLog.serviceStart(\"x\")",
                "ringLog.link(it.copy(host()))",
                "ringLog.link(it, deviceId)",
                "sink.write(kind, code, token)",
                "LogRing(file).recordService(kind, code, message)",
            )
        plants.forEach { assertTrue(ringStrangers(it).isNotEmpty(), "planted ring line passed: $it") }
        assertEquals(emptyList<String>(), ringStrangers("ringLog.serviceStop(stopCode)"))
    }

    @Test
    fun `every exception in a pinned line is reduced to its type name`() {
        val typed = pinned.filter { "typeName(" in it || "errorType" in it || "javaClass" in it }
        assertTrue(typed.size >= TYPED_SITES, "type-name sites not found: ${typed.size}")
        val wrongArgument = Regex("""typeName\((?!e\))""")
        assertEquals(emptyList<String>(), pinned.filter { wrongArgument.containsMatchIn(it) })
    }

    private companion object {
        const val TYPED_SITES = 15
    }
}
