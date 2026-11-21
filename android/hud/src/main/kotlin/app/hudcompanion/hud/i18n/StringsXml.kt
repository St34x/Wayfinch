// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.i18n

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/** One catalog entry: a plain string or a set of plural forms (`other` always present). */
internal sealed interface HudEntry {
    class Text(
        val value: String,
    ) : HudEntry

    class Plural(
        val forms: Map<PluralCategory, String>,
    ) : HudEntry
}

/**
 * Reader of the Android `<resources>` subset the HUD catalogs use: `<string name>` and `<plurals name>` with
 * `<item quantity>`. Android escapes (`\'`, `\"`, `\\`, `\n`, `\t`, `\@`, `\?`, `\uXXXX`) and a pair of surrounding
 * double quotes are understood; anything else (an unknown element or quantity, a duplicate name, a plural without
 * `other`, a DOCTYPE) is a [HudCatalogException], so a typo cannot go unnoticed. Only `java.xml`, which the JVM and
 * Android both have.
 */
internal object StringsXml {
    private val escape = Regex("""\\(u[0-9a-fA-F]{4}|.)""")
    private const val UNICODE_LENGTH = 5
    private const val HEX_RADIX = 16

    fun parse(
        source: String,
        input: InputStream,
    ): Map<String, HudEntry> {
        val root = rootElement(source, input)
        if (root.tagName != "resources") fail(source, "root element must be <resources>, is <${root.tagName}>")
        val entries = LinkedHashMap<String, HudEntry>()
        for (element in elements(root)) {
            val name = element.getAttribute("name")
            if (name.isEmpty()) fail(source, "<${element.tagName}> without a name")
            if (entries.put(name, entry(source, name, element)) != null) fail(source, "duplicate id $name")
        }
        return entries
    }

    private fun rootElement(
        source: String,
        input: InputStream,
    ): Element {
        val document = parseDocument(source, newBuilder(source), readAll(source, input))
        if (document.doctype != null) fail(source, "a DOCTYPE is not allowed")
        return document.documentElement
    }

    private fun readAll(
        source: String,
        input: InputStream,
    ): ByteArray =
        try {
            input.use { it.readBytes() }
        } catch (e: IOException) {
            throw HudCatalogException("$source: cannot be read: ${e.message}", e)
        }

    private fun newBuilder(source: String): DocumentBuilder =
        try {
            val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            builder.setErrorHandler(DefaultHandler()) // fatal errors are thrown; nothing is printed to stderr
            builder
        } catch (e: ParserConfigurationException) {
            throw HudCatalogException("$source: no XML parser: ${e.message}", e)
        }

    private fun parseDocument(
        source: String,
        builder: DocumentBuilder,
        bytes: ByteArray,
    ): Document =
        try {
            builder.parse(ByteArrayInputStream(bytes))
        } catch (e: SAXException) {
            throw HudCatalogException("$source: not well-formed XML: ${e.message}", e)
        }

    private fun entry(
        source: String,
        name: String,
        element: Element,
    ): HudEntry =
        when (element.tagName) {
            "string" -> HudEntry.Text(text(element))
            "plurals" -> plural(source, name, element)
            else -> fail(source, "unknown element <${element.tagName}> (id $name)")
        }

    private fun plural(
        source: String,
        name: String,
        element: Element,
    ): HudEntry.Plural {
        val forms = LinkedHashMap<PluralCategory, String>()
        for (item in elements(element)) {
            if (item.tagName != "item") fail(source, "$name: unknown element <${item.tagName}> in <plurals>")
            val quantity = item.getAttribute("quantity")
            val category = PluralCategory.ofQuantity(quantity) ?: fail(source, "$name: unknown quantity '$quantity'")
            if (forms.put(category, text(item)) != null) fail(source, "$name: duplicate quantity $quantity")
        }
        if (PluralCategory.OTHER !in forms) fail(source, "$name: <plurals> without quantity other")
        return HudEntry.Plural(forms)
    }

    private fun elements(parent: Element): List<Element> {
        val children = parent.childNodes
        return (0 until children.length).mapNotNull { children.item(it) as? Element }
    }

    private fun text(element: Element): String {
        val trimmed = element.textContent.trim()
        val quoted = trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')
        val body = if (quoted) trimmed.substring(1, trimmed.length - 1) else trimmed
        return escape.replace(body) { match ->
            val code = match.groupValues[1]
            when {
                code.length == UNICODE_LENGTH -> Char(code.substring(1).toInt(HEX_RADIX)).toString()
                code == "n" -> "\n"
                code == "t" -> "\t"
                else -> code
            }
        }
    }

    private fun fail(
        source: String,
        message: String,
    ): Nothing = throw HudCatalogException("$source: $message")
}
