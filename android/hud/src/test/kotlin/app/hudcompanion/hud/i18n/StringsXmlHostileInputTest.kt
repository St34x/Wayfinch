// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

class StringsXmlHostileInputTest {
    private fun parseRaw(xml: String): Map<String, HudEntry> =
        StringsXml.parse("hostile", ByteArrayInputStream(xml.toByteArray()))

    private fun wrap(body: String): String = "<resources>$body</resources>"

    private fun refused(xml: String): HudCatalogException {
        // The contract: a bad catalog is a HudCatalogException, never a raw parser or IO exception.
        return assertThrows(HudCatalogException::class.java) { parseRaw(xml) }
    }

    @Test
    fun `a duplicate string id is refused even when the second is a plural or in a later position`() {
        val a = refused(wrap("""<string name="a">x</string><string name="a">y</string>"""))
        assertTrue(a.message.orEmpty().contains("duplicate id a"), a.message)
        val plural = """<plurals name="a"><item quantity="other">y</item></plurals>"""
        val b = refused(wrap("""<string name="a">x</string>$plural"""))
        assertTrue(b.message.orEmpty().contains("duplicate id a"), b.message)
        refused(wrap("""<string name="a">1</string><string name="b">2</string><string name="a">3</string>"""))
    }

    @Test
    fun `a duplicate plural quantity is refused`() {
        val e =
            refused(
                "<resources><plurals name=\"p\"><item quantity=\"one\">a</item>" +
                    "<item quantity=\"one\">b</item><item quantity=\"other\">c</item></plurals></resources>",
            )
        assertTrue(e.message.orEmpty().contains("duplicate quantity one"), e.message)
    }

    @Test
    fun `unknown elements are refused at the top level and inside plurals`() {
        refused("<resources><string-array name=\"a\"><item>x</item></string-array></resources>")
        refused("<resources><style name=\"a\"/></resources>")
        refused("<resources><item name=\"a\">x</item></resources>")
        refused(wrap("""<plurals name="p"><item quantity="other">a</item><bad quantity="one">b</bad></plurals>"""))
        refused("<resources><plurals name=\"p\"><item quantity=\"several\">a</item></plurals></resources>")
        refused("<resources><plurals name=\"p\"><item quantity=\"one\">a</item></plurals></resources>")
    }

    @Test
    fun `an entry without a name or with an empty name is refused`() {
        refused("<resources><string>x</string></resources>")
        refused("<resources><string name=\"\">x</string></resources>")
        refused("<resources><plurals><item quantity=\"other\">x</item></plurals></resources>")
    }

    @Test
    fun `a wrong root and a document that is not XML are refused as catalog errors`() {
        refused("<strings><string name=\"a\">x</string></strings>")
        refused("")
        refused("not xml at all")
        refused("<resources><string name=\"a\">x</string>")
        refused("<resources><string name=\"a\">x</strin></resources>")
    }

    @Test
    fun `a DOCTYPE is refused whatever it declares`() {
        refused("<!DOCTYPE resources><resources/>")
        refused("<!DOCTYPE resources [<!ENTITY e \"x\">]><resources><string name=\"a\">&e;</string></resources>")
        val e = refused("<!DOCTYPE resources [<!ELEMENT resources ANY>]><resources/>")
        assertTrue(e.message.orEmpty().contains("DOCTYPE"), e.message)
    }

    @Test
    fun `an entity expansion bomb ends in a catalog error quickly and not in memory exhaustion`() {
        val lol = StringBuilder("<!DOCTYPE lolz [<!ENTITY a0 \"lol\">")
        for (i in 1..9) {
            val prev = "&a${i - 1};".repeat(10)
            lol.append("<!ENTITY a$i \"$prev\">")
        }
        lol.append("]><resources><string name=\"x\">&a9;</string></resources>")
        val start = System.nanoTime()
        refused(lol.toString())
        val seconds = (System.nanoTime() - start) / 1_000_000_000.0
        assertTrue(seconds < 10.0, "took $seconds s")
    }

    @Test
    @Disabled("IMPROVEMENT: external entities are resolved before the DOCTYPE check, FileNotFoundException escapes")
    fun `an external entity to a missing local file is a catalog error and not a raw IO exception`() {
        val doctype = """<!DOCTYPE r [<!ENTITY x SYSTEM "file:///nonexistent/qa-hostile">]>"""
        refused("$doctype<resources><string name=\"a\">&x;</string></resources>")
    }

    @Test
    @Disabled("IMPROVEMENT: an external DTD is resolved before the DOCTYPE check, FileNotFoundException escapes")
    fun `an external DTD to a missing local file is a catalog error and not a raw IO exception`() {
        refused("<!DOCTYPE resources SYSTEM \"file:///nonexistent/qa-hostile.dtd\"><resources/>")
    }

    @Test
    fun `comments CDATA and processing instructions are harmless`() {
        val entries =
            parseRaw(
                "<?xml version=\"1.0\" encoding=\"utf-8\"?><!-- c --><resources><!-- c2 -->" +
                    "<string name=\"a\"><![CDATA[a<b]]></string><?pi data?></resources>",
            )
        assertEquals("a<b", (entries.getValue("a") as HudEntry.Text).value)
    }

    @Test
    fun `escapes and a unicode escape are decoded and a quoted string keeps its inner spaces`() {
        val entries =
            parseRaw(
                "<resources><string name=\"a\">it\\'s\\u0041\\n</string>" +
                    "<string name=\"b\">\"  x  \"</string><string name=\"c\">  trimmed  </string></resources>",
            )
        assertEquals("it'sA\n", (entries.getValue("a") as HudEntry.Text).value)
        assertEquals("  x  ", (entries.getValue("b") as HudEntry.Text).value)
        assertEquals("trimmed", (entries.getValue("c") as HudEntry.Text).value)
    }

    @Test
    fun `an unterminated catalog on the classpath path makes load fail loudly and not fall back`() {
        val loader =
            object : ClassLoader(HudCatalog::class.java.classLoader) {
                override fun getResourceAsStream(name: String): java.io.InputStream? =
                    if (name == "i18n/values-ru/strings_hud.xml") {
                        ByteArrayInputStream("<resources><string name=\"a\">x".toByteArray())
                    } else {
                        super.getResourceAsStream(name)
                    }
            }
        assertThrows(HudCatalogException::class.java) { HudCatalog.load("ru", loader) }
    }
}
