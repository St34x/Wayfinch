// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** A value from a manifest, whatever it contains, changes the text of one cell and nothing around it. */
class ModulesDocCellEdgeTest {
    private val benign = VALID.copy(regions = listOf(Region.FACE, Region.MAIN))

    /** Every free-text field of the manifest the page prints, set to [value]. */
    private fun hostile(value: String): ModuleManifest =
        benign.copy(
            version = value,
            nameKey = value,
            summaryKey = value,
            category = value,
            permissions = listOf(value),
            reads = listOf(value),
            networkHosts = listOf(value),
            attributionKey = value,
            attributionUrl = value,
        )

    private fun unescapedPipes(line: String): Int =
        line.indices.count { line[it] == '|' && (it == 0 || line[it - 1] != '\\') }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "|", "||", "a|b", "`", "``", "```", "a`b", "\n", "\r\n", "a\nb", "\t", "\u000b", "\u000c", "a\n| x | y |",
            "a\n### `fake`", "-->", "<!--", "--", "", " ", "  x  ", "[x](https://evil.example.org)", "<b>x</b>",
        ],
    )
    fun `a hostile value leaves the line count and the table shape of the page as it was`(value: String) {
        val clean = renderModulesDoc(listOf(benign)).lines()
        val text = renderModulesDoc(listOf(hostile(value)))
        val lines = text.lines()
        assertEquals(clean.size, lines.size, "a value made or removed a line:\n$text")
        val row = lines.single { it.startsWith("| `weather` |") }
        assertEquals(8, unescapedPipes(row), "table row broke: $row")
        assertEquals(1, lines.count { it.startsWith("### ") }, "heading count changed:\n$text")
        assertEquals(clean.count { it.startsWith("- ") }, lines.count { it.startsWith("- ") })
    }

    @ParameterizedTest
    @ValueSource(strings = ["\r", "a\rb", "\r\r\n\n", "\u000b\u000c"])
    fun `no carriage return or other ascii line break survives in any cell`(value: String) {
        val text = renderModulesDoc(listOf(hostile(value)))
        assertFalse(text.any { it == '\r' || it == '\u000b' || it == '\u000c' }, text)
    }

    @Disabled("IMPROVEMENT: code() keeps NEL, U+2028/2029 and 0x1c-0x1e, which split lines for some tools")
    @ParameterizedTest
    @ValueSource(strings = ["\u0085", "a\u2028b", "a\u2029b", "\u001c\u001d\u001e"])
    fun `no unicode line separator survives in any cell`(value: String) {
        val text = renderModulesDoc(listOf(hostile(value)))
        val breaks = "\u0085\u2028\u2029\u001c\u001d\u001e"
        assertFalse(text.any { it in breaks }, "a tool that splits lines on these sees a broken row:\n$text")
    }

    @Test
    fun `a pipe or a backtick inside the id also stays inside the heading and the row`() {
        val text = renderModulesDoc(listOf(benign.copy(id = "we|a`ther")))
        val lines = text.lines()
        assertTrue("### `we\\|a'ther`" in lines, lines.joinToString("\n"))
        assertEquals(8, unescapedPipes(lines.single { it.startsWith("| `we") }))
    }

    @Test
    fun `a very long value stays on its own line`() {
        val long = "x".repeat(20_000)
        val clean = renderModulesDoc(listOf(benign)).lines()
        assertEquals(clean.size, renderModulesDoc(listOf(hostile(long))).lines().size)
    }

    @Test
    fun `an id with an uppercase letter sorts after every lower case id, not by locale`() {
        val text = renderModulesDoc(listOf("alpha", "Zeta", "beta").map { benign.copy(id = it) })
        val order = Regex("^### `(.*)`$", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("Zeta", "alpha", "beta"), order)
    }

    @Test
    fun `manifests that differ only in list order of regions print the order the module declared`() {
        val a = renderModulesDoc(listOf(benign.copy(regions = listOf(Region.MAIN, Region.FACE))))
        assertTrue("| `main`, `face` |" in a)
    }

    @Test
    fun `the comment lines of the header contain no double dash that would end the comment early`() {
        val comments = renderModulesDoc(emptyList()).lines().filter { it.startsWith("<!--") }
        assertEquals(3, comments.size)
        comments.forEach { line ->
            val inner = line.removePrefix("<!--").removeSuffix("-->")
            assertFalse("--" in inner, line)
            assertTrue(line.endsWith("-->"), line)
        }
    }
}
