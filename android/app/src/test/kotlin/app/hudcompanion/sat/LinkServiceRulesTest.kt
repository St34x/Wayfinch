// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.343, SAT-PL-83 and -84 (source part): the link service package starts no activity (S16), writes no log line
 * (reasons and codes only, and today none), creates no mutable `PendingIntent`, and the service is sticky (the
 * restart after a kill, gated by the wish). The device rows are in `LinkServiceInstrumentedTest`.
 */
class LinkServiceRulesTest {
    private val serviceDir = "app/src/main/kotlin/app/hudcompanion/service"
    private val banned =
        Regex(
            """\bstartActivit(y|ies)\b|\bLog\.\w|\bprintln\(|System\.(out|err)|FLAG_MUTABLE|START_NOT_STICKY|""" +
                """START_REDELIVER_INTENT|setSubText|setTicker|setFullScreenIntent""",
        )

    /**
     * T1.345, spec B-22: the one text line of the notification comes from the link formatter (an enum and `Int?`
     * values), never a string.
     */
    private val outsideText = Regex("""setContentText\((?!linkText\()""")

    private fun sources(): Map<String, String> =
        File(androidRoot, serviceDir)
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.name to it.readText() }

    private fun problems(files: Map<String, String>): List<String> =
        buildList {
            files.forEach { (name, text) -> banned.findAll(text).forEach { add("$name: ${it.value}") } }
            files.forEach { (name, text) ->
                outsideText.findAll(text).forEach { add("$name: ${it.value} not the formatter") }
            }
            if (files["LinkService.kt"]?.contains("return START_STICKY") != true) add("LinkService is not sticky")
        }

    @Test
    fun `the service starts no activity, logs nothing, shows no text line and is sticky`() {
        val files = sources()
        assertTrue("LinkService.kt" in files && "LinkSession.kt" in files, "the walk missed the service: ${files.keys}")
        assertEquals(emptyList<String>(), problems(files))
    }

    @Test
    fun `planted activity start, log line, message text and a non-sticky return fail the rule`() {
        val files = sources()
        val text = files.getValue("LinkService.kt")
        val plants =
            listOf(
                "startForeground(" to "startActivity(Intent()); startForeground(",
                "startForeground(" to "android.util.Log.i(\"t\", \"x\"); startForeground(",
                ".setContentText(linkText(" to ".setContentText(text); setContentText(linkText(",
                "return START_STICKY" to "return START_NOT_STICKY",
            )
        plants.forEach { (old, new) ->
            val planted = files + ("LinkService.kt" to text.plant(old, new))
            assertTrue(problems(planted).isNotEmpty(), "a planted '$new' passed")
        }
    }
}
