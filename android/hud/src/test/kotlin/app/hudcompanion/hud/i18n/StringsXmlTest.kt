// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

class StringsXmlTest {
    private fun parseDocument(xml: String): Map<String, HudEntry> =
        StringsXml.parse("test", ByteArrayInputStream(xml.toByteArray()))

    // '§' stands for '$' so that a Kotlin raw string can hold a positional placeholder.
    private fun parse(body: String): Map<String, HudEntry> =
        parseDocument("<resources>${body.replace('§', '$')}</resources>")

    private fun text(
        entries: Map<String, HudEntry>,
        id: String,
    ): String = (entries.getValue(id) as HudEntry.Text).value

    private fun rejected(
        body: String,
        message: String,
    ) {
        val e = assertThrows(HudCatalogException::class.java) { parse(body) }
        assertTrue(e.message.orEmpty().contains(message), "${e.message} must contain: $message")
    }

    @Test
    fun `strings and plurals are read`() {
        val entries =
            parse(
                """<string name="a">One</string>
                   <plurals name="p">
                     <item quantity="one">%1§d x</item><item quantity="other">%1§d xs</item>
                   </plurals>""",
            )
        assertEquals("One", text(entries, "a"))
        val forms = (entries.getValue("p") as HudEntry.Plural).forms
        assertEquals("%1\$d x", forms.getValue(PluralCategory.ONE))
        assertEquals("%1\$d xs", forms.getValue(PluralCategory.OTHER))
    }

    @Test
    fun `android escapes and quotes are understood`() {
        val entries =
            parse(
                """<string name="a">it\'s \"ok\" \\ \@x \?y</string>
                   <string name="b">a\nb\tc \u00e9\u0416</string>
                   <string name="c">"  padded  "</string>""",
            )
        assertEquals("it's \"ok\" \\ @x ?y", text(entries, "a"))
        assertEquals("a\nb\tc \u00e9\u0416", text(entries, "b"))
        assertEquals("  padded  ", text(entries, "c"))
    }

    @Test
    fun `a duplicate id an unknown element and a nameless entry are refused`() {
        rejected("""<string name="a">x</string><string name="a">y</string>""", "duplicate id a")
        rejected("""<string-array name="a"/>""", "unknown element <string-array>")
        rejected("""<string>x</string>""", "without a name")
    }

    @Test
    fun `a bad plural is refused`() {
        rejected("""<plurals name="p"><item quantity="one">x</item></plurals>""", "without quantity other")
        rejected("""<plurals name="p"><item quantity="several">x</item></plurals>""", "unknown quantity 'several'")
        rejected(
            """<plurals name="p"><item quantity="other">x</item><item quantity="other">y</item></plurals>""",
            "duplicate quantity other",
        )
        rejected("""<plurals name="p"><string name="q">x</string></plurals>""", "unknown element <string>")
    }

    @Test
    fun `a bad document is refused`() {
        val doctype = """<!DOCTYPE resources []><resources/>"""
        val cases = listOf("<resources>", "<other/>", doctype)
        for (xml in cases) {
            assertThrows(HudCatalogException::class.java) { parseDocument(xml) }
        }
    }
}
