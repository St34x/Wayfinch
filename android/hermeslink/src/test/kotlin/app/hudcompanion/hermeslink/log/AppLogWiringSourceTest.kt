// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.338 wiring (closes REV T1.339 I10): the shipped graph logs through [AppLog] in one place. `EnrolEntry`'s own
 * constructor passes `AppLog`, `LinkEntry` takes `enrol.log` of the one `EnrolEntry`, and the writes-nothing
 * `NoLinkLog` is named in no main file but its own. Each rule also runs on an in-test planted negative.
 */
class AppLogWiringSourceTest {
    private val main = File("src/main/kotlin/app/hudcompanion/hermeslink")
    private val enrolEntry = File(main, "enroll/EnrolEntry.kt")
    private val linkEntry = File(main, "link/LinkEntry.kt")

    private val shippedGraph = "private constructor(app: Context) : this(app, null, AppLog, EnrolClient(AppLog))"
    private val linkGraph = "return LinkEntry(app, enrol, Seams(enrol.log, LinkTiming(), debuggable))"

    private val noLinkLog = Regex("""\bNoLinkLog\b""")

    private fun namesNoLinkLog(files: Map<String, String>): List<String> =
        files.filter { (name, text) -> name != "NoLinkLog.kt" && noLinkLog.containsMatchIn(text) }.keys.sorted()

    @Test
    fun `EnrolEntry wires AppLog and LinkEntry the log of the one EnrolEntry`() {
        assertTrue(shippedGraph in enrolEntry.readText(), "EnrolEntry does not wire AppLog")
        val link = linkEntry.readText()
        assertTrue("val enrol = EnrolEntry.get(app)" in link && linkGraph in link, "LinkEntry does not take enrol.log")
        val planted = link.replace("Seams(enrol.log,", "Seams(NoLinkLog,")
        assertTrue(linkGraph !in planted, "planted negative passed")
    }

    @Test
    fun `NoLinkLog is named in no main file but its own`() {
        val files = main.walk().filter { it.extension == "kt" }.associate { it.name to it.readText() }
        assertTrue(files.size > 30 && "NoLinkLog.kt" in files, "main sources not scanned: ${files.size}")
        assertEquals(emptyList<String>(), namesNoLinkLog(files))
        val planted = files.getValue("LinkEntry.kt").replace("Seams(enrol.log,", "Seams(NoLinkLog,")
        assertEquals(listOf("LinkEntry.kt"), namesNoLinkLog(files + ("LinkEntry.kt" to planted)))
    }
}
