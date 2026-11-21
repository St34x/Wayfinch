// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import app.hudcompanion.moduleapi.BatteryClass
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModulesDocRenderTest {
    private val weather = VALID.copy(regions = listOf(Region.FACE, Region.MAIN))

    @Test
    fun `a manifest gives its row with the face and main roles`() {
        val row =
            "| `weather` | `1.0.0` | `api.example.com` | `android.permission.ACCESS_COARSE_LOCATION` | " +
                "`location.rounded`, `clock` | `face`, `main` | `periodic`, refresh 3600 s |"
        val lines = renderModulesDoc(listOf(weather)).lines()
        assertTrue(row in lines, "row missing in:\n" + lines.joinToString("\n"))
        val head = lines.indexOf("| Module | Version | Hosts | Permissions | Broker reads | Regions | Battery class |")
        assertEquals("|---|---|---|---|---|---|---|", lines[head + 1])
        assertEquals(row, lines[head + 2])
    }

    @Test
    fun `a manifest gives its facts block of name, summary, category and attribution`() {
        val facts =
            listOf(
                "### `weather`",
                "",
                "- Name: `module_weather_name`",
                "- Summary: `module_weather_summary`",
                "- Category: `information`",
                "- Attribution: `attribution_weather` - `https://example.com/credit`",
            )
        val lines = renderModulesDoc(listOf(weather)).lines()
        val start = lines.indexOf("### `weather`")
        assertEquals(facts, lines.subList(start, start + facts.size))
    }

    @Test
    fun `empty lists, no refresh and no attribution are written as words`() {
        val bare =
            VALID.copy(
                id = "bare",
                permissions = emptyList(),
                reads = emptyList(),
                networkHosts = emptyList(),
                regions = emptyList(),
                batteryClass = BatteryClass.EVENT,
                refreshS = null,
                attributionKey = null,
                attributionUrl = null,
            )
        val text = renderModulesDoc(listOf(bare))
        assertTrue("| `bare` | `1.0.0` | none (our server only) | none | none | none | `event` |" in text.lines())
        assertTrue("- Attribution: none" in text.lines())
    }

    @Test
    fun `no module gives one line that says so and no table`() {
        val text = renderModulesDoc(emptyList())
        assertEquals(1, text.lines().count { it == "No module is installed under `android/modules/` yet." })
        assertFalse("| Module |" in text)
        assertFalse("## Facts" in text)
    }

    @Test
    fun `modules are sorted by id and the input order does not matter`() {
        val a = VALID.copy(id = "alpha")
        val z = VALID.copy(id = "zulu")
        val text = renderModulesDoc(listOf(z, a))
        assertEquals(text, renderModulesDoc(listOf(a, z)))
        assertTrue(text.indexOf("| `alpha` |") < text.indexOf("| `zulu` |"))
        assertTrue(text.indexOf("### `alpha`") < text.indexOf("### `zulu`"))
    }

    @Test
    fun `a pipe, a backtick or a line break in a value cannot break the table`() {
        val hostile = weather.copy(permissions = listOf("a|b`c\nd"))
        val row = renderModulesDoc(listOf(hostile)).lines().single { it.startsWith("| `weather` |") }
        assertEquals(8, row.count { it == '|' } - row.windowed(2).count { it == "\\|" })
        assertTrue("`a\\|b'c d`" in row)
    }

    @Test
    fun `the text ends with one newline, uses no carriage return and is the same every time`() {
        val text = renderModulesDoc(listOf(weather))
        assertTrue(text.endsWith("\n") && !text.endsWith("\n\n"))
        assertFalse('\r' in text)
        assertEquals(text, renderModulesDoc(listOf(weather)))
    }

    @Test
    fun `two manifests with one id are refused`() {
        assertThrows(IllegalArgumentException::class.java) { renderModulesDoc(listOf(VALID, VALID)) }
    }

    @Test
    fun `the page never names a screen side`() {
        val all = weather.copy(regions = Region.entries.toList())
        val text = renderModulesDoc(listOf(all))
        assertTrue("`face`, `main`, `full`, `system`" in text)
        assertFalse(Regex("(?i)\\b(left|right)\\b").containsMatchIn(text))
    }
}
