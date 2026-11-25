// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable

/**
 * The link rule and the parse of the chat Markdown, over the real CommonMark parser that Markwon core uses. What a view
 * does with a node (spans, taps) needs Android and is proved by the instrumented class; here the question is which
 * destinations the parser hands to the one rule, and that code, HTML and images never become a link.
 */
class ChatMarkdownLinkTest {
    private val parser = Parser.builder().build()

    /** Every node of the tree, parents before children, found with an explicit stack (no recursion on a deep tree). */
    private fun nodes(source: String): List<Node> {
        val found = mutableListOf<Node>()
        val pending = ArrayDeque<Node>()
        pending.addLast(parser.parse(source))
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            found += node
            var child = node.lastChild
            while (child != null) {
                pending.addLast(child)
                child = child.previous
            }
        }
        return found
    }

    private fun links(source: String): List<String> = nodes(source).filterIsInstance<Link>().map { it.destination }

    private fun opens(source: String): List<String> = links(source).filter { HttpsLink.accepts(it) }

    private inline fun <reified T : Node> count(source: String): Int = nodes(source).count { it is T }

    /** Looks a class up without running its initialiser (Markwon's own classes expect Android). */
    private fun load(name: String): Class<*> = Class.forName(name, false, javaClass.classLoader)

    private fun literals(source: String): String =
        nodes(source).filterIsInstance<Text>().joinToString("") { it.literal }

    @Test
    fun `an https destination with a host is accepted in any case, every other one is not`() {
        listOf(
            "https://example.org",
            "HTTPS://EXAMPLE.ORG",
            "https://example.org/a?b=1#c",
            "https://u@example.org:8443/x",
        ).forEach { assertTrue(HttpsLink.accepts(it), it) }
        listOf(
            "http://example.org",
            "javascript:alert(1)",
            "intent://scan/#Intent;scheme=zxing;package=com.example;end",
            "file:///sdcard/x",
            "content://com.example.provider/x",
            "data:text/html;base64,AAAA",
            "tel:+100",
            "mailto:a@example.org",
            "/path",
            "example.org",
            "https:no-host",
            "https://",
            "https:///x",
            "https://?q=1",
            "https://u@/x",
            "https://:443/x",
            "https://exa mple.org",
            "https://example.org/\u0000",
            "",
        ).forEach { assertFalse(HttpsLink.accepts(it), it) }
    }

    @Test
    fun `bold, italics in both spellings, code and both list kinds are parsed as such`() {
        assertEquals(1, count<StrongEmphasis>("a **b** c"))
        assertEquals("a b c", literals("a **b** c"))
        assertEquals(2, count<Emphasis>("*i* and _j_"))
        assertEquals(1, count<Code>("inline `x` code"))
        assertEquals(1, count<FencedCodeBlock>("```\nline 1\n  line 2\n```"))
        assertEquals(1, count<IndentedCodeBlock>("para\n\n    indented code"))
        assertEquals(1, count<BulletList>("- one\n- two"))
        assertEquals(1, count<OrderedList>("1. a\n2. b"))
    }

    @Test
    fun `a fenced block keeps its line breaks and spaces and its markup is text, not a node`() {
        val block =
            nodes(
                "```\n  **y**   [a](https://example.org)\nsecond\n```",
            ).filterIsInstance<FencedCodeBlock>().single()
        assertEquals("  **y**   [a](https://example.org)\nsecond\n", block.literal)
        assertEquals(0, count<StrongEmphasis>("```\n**y**\n```"))
        assertEquals(emptyList<String>(), links("```\n[a](https://example.org)\n```"))
    }

    @Test
    fun `a bracket link and an angle-bracket address are links, a bare address is not`() {
        assertEquals(listOf("https://example.org"), opens("[docs](https://example.org)"))
        assertEquals(listOf("https://example.org"), opens("<https://example.org>"))
        assertEquals(emptyList<String>(), links("see https://example.org and www.example.org"))
        assertEquals("see https://example.org", literals("see https://example.org"))
    }

    @Test
    fun `no scheme but https reaches the rule as an openable link`() {
        val risky =
            listOf(
                "[open](javascript:alert(1))",
                "<javascript:alert(1)>",
                "[scan](intent://scan/#Intent;scheme=zxing;package=com.example;end)",
                "[f](file:///sdcard/x)",
                "[c](content://com.example.provider/x)",
                "[site](http://example.org)",
                "[call](tel:+100)",
                "[m](mailto:a@example.org)",
                "[rel](/path)",
                "[d](data:text/html;base64,AAAA)",
                "[x](https:no-host)",
                "[x](https://)",
            )
        risky.forEach { assertEquals(emptyList<String>(), opens(it), it) }
        assertEquals(listOf("https://example.org/a?b=1"), opens("[site](https://example.org/a?b=1)"))
        assertEquals(listOf("HTTPS://EXAMPLE.ORG"), opens("[SITE](HTTPS://EXAMPLE.ORG)"))
    }

    @Test
    fun `an image is an image node with its alt text, never a link, and a linked image keeps only its outer link`() {
        val remote = "![pixel](https://tracker.example.org/p.png?u=1)"
        assertEquals(1, count<Image>(remote))
        assertEquals(emptyList<String>(), links(remote))
        assertEquals("pixel", literals(remote))
        val data = "![chart](data:image/png;base64,iVBORw0KGgo=)"
        assertEquals(1, count<Image>(data))
        assertEquals(emptyList<String>(), links(data))
        assertEquals("chart", literals(data))
        val linked = "[![x](https://example.org/i.png)](https://example.org)"
        assertEquals(listOf("https://example.org"), opens(linked))
        assertEquals(1, count<Image>(linked))
    }

    @Test
    fun `raw html is html nodes, never a link, and an html anchor stays out of the link rule`() {
        val cases =
            listOf(
                "<script>alert(1)</script>",
                "<img src=\"https://tracker.example.org/p.png\">",
                "<a href=\"intent://x#Intent;end\">tap</a>",
                "<b>x</b>",
                "<div>\nblock\n</div>",
            )
        cases.forEach {
            assertEquals(emptyList<String>(), links(it), it)
            assertTrue(count<HtmlInline>(it) + count<HtmlBlock>(it) > 0, "html node: $it")
        }
    }

    @Test
    fun `code shows markup and links literally, so nothing inside it is clickable`() {
        val inline = "`**x** [a](https://example.org)`"
        assertEquals(0, count<StrongEmphasis>(inline))
        assertEquals(emptyList<String>(), links(inline))
        assertEquals("**x** [a](https://example.org)", nodes(inline).filterIsInstance<Code>().single().literal)
        val fenced = "```\n<img src=https://example.org/i.png>\n[a](intent://x)\n**y**\n```"
        assertEquals(emptyList<String>(), links(fenced))
        assertEquals(0, count<Image>(fenced) + count<HtmlBlock>(fenced) + count<HtmlInline>(fenced))
    }

    @Test
    fun `lists nest three deep and fifty deep without a crash`() {
        val three = "- a\n  1. b\n     - c"
        assertEquals(2, count<BulletList>(three))
        assertEquals(1, count<OrderedList>(three))
        val fifty = (0 until 50).joinToString("\n") { "${"  ".repeat(it)}- level $it" }
        assertEquals(50, count<BulletList>(fifty), "one list per level")
    }

    @Test
    fun `an answer of two hundred thousand characters with every element parses whole`() {
        val inline = "**b** *i* `c` [a](https://example.org) ![p](https://t.example.org/p.png) <b>x</b>\n\n"
        val blocks = "- l\n\n```\nf\n```\n\n"
        val unit = inline + blocks
        val source = unit.repeat(200_000 / unit.length + 1).take(200_000)
        assertEquals(200_000, source.length)
        assertTrue(count<Link>(source) > 1_900, "every unit of the answer reached the tree")
        assertTrue(count<Image>(source) > 1_900 && count<FencedCodeBlock>(source) > 1_900)
    }

    @Test
    fun `markup that spans two parts is literal until the last part closes it`() {
        val first = "start **bold"
        val second = " end** done"
        assertEquals(0, count<StrongEmphasis>(first))
        assertEquals("start **bold", literals(first))
        assertEquals(1, count<StrongEmphasis>(first + second))
        assertEquals("start bold end done", literals(first + second))
    }

    @Test
    fun `a text without markup is one paragraph holding exactly the text`() {
        val plain = "Hello there, 2 + 2 = 4 (really)."
        assertEquals(plain, literals(plain))
        assertEquals(
            0,
            count<StrongEmphasis>(plain) + count<Emphasis>(plain) + count<Link>(plain) + count<BlockQuote>(plain),
        )
    }

    @Test
    fun `a touch shorter than the long press is a tap, one that lasted as long is not`() {
        assertTrue(HttpsLink.isTap(0, 500))
        assertTrue(HttpsLink.isTap(499, 500))
        assertFalse(HttpsLink.isTap(500, 500))
        assertFalse(HttpsLink.isTap(2_000, 500))
    }

    @Test
    fun `no image, html or linkify module is on the runtime classpath`() {
        listOf(
            "io.noties.markwon.image.ImagesPlugin",
            "io.noties.markwon.html.HtmlPlugin",
            "io.noties.markwon.linkify.LinkifyPlugin",
            "io.noties.markwon.ext.tables.TablePlugin",
        ).forEach { name ->
            assertThrows(ClassNotFoundException::class.java, Executable { load(name) }, name)
        }
        assertTrue(load("io.noties.markwon.Markwon").name.isNotEmpty(), "core itself is there")
    }
}
