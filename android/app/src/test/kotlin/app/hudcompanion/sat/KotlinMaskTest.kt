// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The lexer behind the UI string rules ([maskKotlin]): comments and literal text go, code and quotes stay. */
class KotlinMaskTest {
    /** What is left of [source] once the blanks are removed, so an assertion reads as the code that survives. */
    private fun code(source: String) = maskKotlin(source).filterNot { it.isWhitespace() }

    @Test
    fun `the result has the length and the line breaks of the source`() {
        val source = "val a = \"x\\ny\" // c\r\n/* a\nb */ val b = \"\"\"r\nw\"\"\"\n"
        val masked = maskKotlin(source)
        assertEquals(source.length, masked.length)
        assertEquals(source.indices.filter { source[it] == '\n' }, masked.indices.filter { masked[it] == '\n' })
        assertEquals(source.count { it == '\r' }, masked.count { it == '\r' })
    }

    @Test
    fun `comments are blanked and block comments nest`() {
        assertEquals("vala=1", code("val a = 1 // Text(\"x\")"))
        assertEquals("vala=1valb", code("val a = 1 /* c */ val b"))
        assertEquals("ab", code("a /* outer /* inner */ still outer */ b"))
        assertEquals("ab", code("a /** doc // not a line comment */ b"))
        assertEquals("a", code("a /* unterminated"))
    }

    @Test
    fun `a string keeps its quotes and loses its text`() {
        assertEquals("vals=\"\"+t", code("val s = \"abc\" + t"))
        assertEquals("f(\"\",\"\")", code("f(\"a\", \"b\")"))
        assertEquals("\"\"", code("\"\""))
    }

    @Test
    fun `comment markers inside a string are text`() {
        assertEquals("a(\"\");b", code("a(\"a//b\") ; b"))
        assertEquals("x=\"\";Text(\"\")", code("x = \"image/*\" ; Text(\"Hi\") /** d */"))
        assertEquals("v=\"\"w", code("v = \"**/*.kt\" w"))
    }

    @Test
    fun `a quote inside a comment, a character literal or a backtick name is not a string`() {
        assertEquals("ab", code("a // it's \"quoted\n b"))
        assertEquals("valc=;vald=", code("val c = '\"'; val d = '\\''"))
        assertEquals("fun(){}", code("fun `a // \" b` () {}"))
        assertEquals("valu=", code("val u = '\\u0041'"))
    }

    @Test
    fun `an escaped quote does not end a string`() {
        assertEquals("f(\"\")g", code("f(\"a\\\"b\") g"))
        assertEquals("f(\"\")g", code("f(\"a\\\\\") g"))
    }

    @Test
    fun `a raw string ends on a run of quotes and its last three close it`() {
        assertEquals("v=\"\"\"\"\"\"w", code("v = \"\"\"a \"b\" c\"\"\" w"))
        assertEquals("v=\"\"\"\"\"\"w", code("v = \"\"\"a\"\"\"\" w"))
        assertEquals("\"\"\"\"\"\"x", code("\"\"\"//\n/*\"\"\" x"))
    }

    @Test
    fun `the expression of a template is code`() {
        assertEquals("a(\"\")b", code("a(\"\$x and \$y\") b"))
        assertEquals("a(\"Text(\"\")\")b", code("a(\"pre \${ Text(\"in\") } post\") b"))
        assertEquals("a(\"f(\"\")\")", code("a(\"\${ f(\"x\") }\")"))
    }

    @Test
    fun `braces inside a template expression do not end it early`() {
        assertEquals("\"run{1}\";Text(\"\")", code("\"\${ run { 1 } } // not a comment\" ; Text(\"x\")"))
    }

    @Test
    fun `a string with a dollar prefix only opens a template on that many dollars`() {
        // $$"..." (Kotlin 2.2): `${` is text, `$${` is a template
        assertEquals("v=\$\$\"\";w(\"\")", code("v = \$\$\"a \${not} b\" ; w(\"x\")"))
        assertEquals("v=\$\$\"f(1)\"", code("v = \$\$\"a \$\${ f(1) } b\""))
    }

    @Test
    fun `an unterminated string ends at the line break instead of swallowing the file`() {
        val lines = maskKotlin("val s = \"oops\nText(\"x\")\n").lines()
        assertEquals("val s = \"", lines[0].trim())
        assertEquals("Text(\"\")", lines[1].filterNot { it == ' ' })
    }
}
