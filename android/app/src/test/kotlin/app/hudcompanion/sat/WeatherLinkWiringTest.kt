// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * WEATHER-PHONE in the operator's APK: the weather controller's server port is the link of the process (debug and
 * prototype: the owner's link after the chat entry, as the chat's own link), never a fixed `{ null }` that leaves
 * weather `offline` for good; release has no link screen, so its WeatherLinks is null; app main names no owner (A8).
 */
class WeatherLinkWiringTest {
    private val process = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/weather/WeatherProcess.kt")
    private val debugLinks = File(androidRoot, "app/src/debug/kotlin/app/hudcompanion/weather/WeatherLinks.kt")
    private val releaseLinks = File(androidRoot, "app/src/release/kotlin/app/hudcompanion/weather/WeatherLinks.kt")

    private val ownerLink = Regex("""\{ ChatEntry\.first\(app\) \{ LinkEntry\.get\(app\)\.link\(\) \} \}""")

    private fun findings(
        main: String,
        debug: String,
    ): List<String> =
        buildList {
            if ("LinkWeatherSource(WeatherLinks.of(app))" !in main) add("WeatherProcess skips WeatherLinks.of(app)")
            if (Regex("""LinkWeatherSource\(\s*\{\s*null\s*\}\s*\)""").containsMatchIn(main)) add("a null link owner")
            if (!ownerLink.containsMatchIn(debug)) add("debug WeatherLinks: not the owner link after the chat")
        }

    @Test
    fun `the debug and prototype weather source is the owner's link, asked after the chat entry`() {
        assertEquals(emptyList<String>(), findings(process.readText(), debugLinks.readText()))
        assertTrue("{ { null } }" in releaseLinks.readText(), "release WeatherLinks has no link")
    }

    @Test
    fun `planted negative - the null owner of the merge and a debug link that skips the chat entry are found`() {
        val main = process.readText()
        val nullOwner = main.plant("LinkWeatherSource(WeatherLinks.of(app))", "LinkWeatherSource({ null })")
        assertEquals(2, findings(nullOwner, debugLinks.readText()).size)
        val skipped = debugLinks.readText().plant("ChatEntry.first(app) { LinkEntry.get(app).link() }", "null")
        assertEquals(1, findings(main, skipped).size)
    }
}
