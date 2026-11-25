// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The parts of the chat Markdown no JVM rig can run, pinned in the sources and the lock file: which Markwon artifacts
 * ship, which plugin the one instance uses, that the stored and copied text is the text as received, and that the
 * code adds no length or element cap. Every rule has a planted negative so a regex that never matches cannot pass.
 */
class ChatMarkdownSourceRulesTest {
    private fun code(name: String) = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/$name").readText()

    private val views = code("AssistantViews.kt")
    private val markdown = code("ChatMarkdown.kt")
    private val lock =
        File(androidRoot, "app/gradle.lockfile").readLines().filter {
            !it.startsWith("#") &&
                it.isNotBlank()
        }
    private val catalog = File(androidRoot, "gradle/libs.versions.toml").readText()

    private fun between(
        text: String,
        from: String,
        to: String,
    ): String {
        val start = text.indexOf(from)
        assertTrue(start >= 0, "$from not found")
        return text.substring(start, text.indexOf(to, start))
    }

    private fun mainSources(): List<File> =
        File(androidRoot, "app/src/main")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

    private val extraModules = Regex("""io\.noties\.markwon:(?!core:)\S+""")

    @Test
    fun `the lock file holds markwon core and its commonmark parser and no other markwon module`() {
        val modules = lock.map { it.substringBefore('=') }
        assertTrue(modules.any { it.startsWith("io.noties.markwon:core:") }, "markwon core is locked")
        assertTrue(modules.any { it.startsWith("com.atlassian.commonmark:commonmark:") }, "its parser is locked")
        assertEquals(
            emptyList<String>(),
            modules.filter { extraModules.containsMatchIn(it) },
            "only core of Markwon ships",
        )
        assertEquals(1, modules.count { it.startsWith("io.noties.markwon:") })
        val planted = modules + "io.noties.markwon:image:4.6.2"
        assertTrue(planted.any { extraModules.containsMatchIn(it) }, "a planted image module line passed")
        val html = modules + "io.noties.markwon:html:4.6.2"
        assertTrue(html.any { extraModules.containsMatchIn(it) }, "a planted html module line passed")
    }

    @Test
    fun `the version catalog names the core library only`() {
        val libraries = Regex("""io\.noties\.markwon:[a-z-]+""").findAll(catalog).map { it.value }.toList()
        assertEquals(listOf("io.noties.markwon:core"), libraries)
    }

    private val banned =
        Regex(
            """io\.noties\.markwon\.(image|html|linkify|ext|syntax|recycler|editor|inline|simple)|Html\.|fromHtml|""" +
                """Linkify|autoLink|WebView|setTextIsSelectable""",
        )

    @Test
    fun `no source of the app imports a Markwon image, html, linkify or extension module or renders html`() {
        val hits = mainSources().filter { banned.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(emptyList<String>(), hits)
        assertTrue(
            banned.containsMatchIn("import io.noties.markwon.image.ImagesPlugin"),
            "a planted image import passed",
        )
        assertTrue(banned.containsMatchIn("import io.noties.markwon.html.HtmlPlugin"), "a planted html import passed")
        assertTrue(
            banned.containsMatchIn("import io.noties.markwon.linkify.LinkifyPlugin"),
            "a planted linkify import passed",
        )
    }

    @Test
    fun `the one Markwon instance uses the project's own link plugin and no other plugin`() {
        val uses =
            mainSources().flatMap { f ->
                Regex("""usePlugin\(([^)]*\)?)""").findAll(f.readText()).map {
                    f.name to
                        it.value
                }
            }
        assertEquals(listOf("ChatMarkdown.kt" to "usePlugin(httpsLinkPlugin(open, look)"), uses)
        assertEquals(1, mainSources().count { it.readText().contains("Markwon.builder(") })
        val planted = Regex("""usePlugin\(\w*(Images|Html|Linkify)\w*""")
        assertFalse(planted.containsMatchIn(markdown))
        assertTrue(planted.containsMatchIn("x.usePlugin(HtmlPlugin.create())"))
    }

    @Test
    fun `the look is OPEN-6 A from tokens only, and no linkify module makes bare addresses links (OPEN-7)`() {
        val look = between(markdown, "private fun chatLook(", "/** What a chat link may be")
        listOf(
            "linkColor(style.accent)",
            "isLinkUnderlined(true)",
            "codeBackgroundColor(codeBackground)",
            "codeBlockBackgroundColor(codeBackground)",
            "codeTypeface(Typeface.MONOSPACE)",
            "codeTextSize(codeSize)",
            "style.spPx(Type.Phone.MONO_SP)",
            "codeTextColor(style.onSurface)",
        ).forEach { assertTrue(look.contains(it), it) }
        assertTrue(markdown.contains("chatLook(style, style.surfaceVariant)"), "code on the card: surface_variant")
        assertTrue(markdown.contains("chatLook(style, style.surfaceWell)"), "code in the bubble: surface_well")
        assertFalse(withoutComments(markdown).contains("inkify"), "no linkify code: bare addresses stay text")
    }

    @Test
    fun `a link opens through the system handler after the tap, with no package or component and no webview`() {
        assertTrue(markdown.contains("Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)"))
        assertTrue(markdown.contains("catch (_: ActivityNotFoundException)"), "no handler: nothing happens")
        assertFalse(
            Regex(
                """setPackage|setComponent|setClass|setSelector|startActivities|FLAG_GRANT|EXTRA_""",
            ).containsMatchIn(markdown),
        )
        val resolver = between(markdown, "builder.linkResolver", "}\n")
        assertTrue(
            resolver.contains("if (HttpsLink.accepts(link)) open("),
            "the tap path checks the rule before it opens",
        )
        assertFalse(
            Regex("""performClick|callOnClick|\.onClick\(|resolve\(""").containsMatchIn(markdown),
            "nothing clicks by itself",
        )
        val factory = between(markdown, "builder.setFactory", "override fun configureConfiguration")
        assertTrue(
            factory.contains("if (HttpsLink.accepts(destination))") && factory.contains("null"),
            "other schemes get no span",
        )
    }

    @Test
    fun `the bubble and the card show their text through one helper and the card copies the text as received`() {
        val bubble = between(views, "fun bubble(", "/**\n     * The full-width answer card")
        val card = between(views, "fun answerCard(", "/** The line under the last question")
        assertTrue(bubble.contains("markdown.show(this, text, inBubble = true)"))
        assertTrue(card.contains("markdown.show(words, text)"))
        assertEquals(1, Regex("""ChatMarkdown\(""").findAll(views).count(), "one helper instance")
        assertFalse(bubble.contains("copy("), "the question bubble has no copy")
        assertTrue(card.contains("setOnLongClickListener { copy(text) }"), "the card copies")
        assertTrue(
            card.contains("words.setOnLongClickListener { copy(text) }"),
            "the words copy, a link press never opens",
        )
        assertTrue(views.contains("ClipData.newPlainText(\"\", text)") && views.contains("EXTRA_IS_SENSITIVE, true"))
    }

    @Test
    fun `nothing flows from the rendered view back into a store or a clip`() {
        val reads = Regex("""\b\w+\.text\b(?![\s]*[=(])""")
        val viewCode = withoutComments(views)
        val markdownCode = withoutComments(markdown)
        assertEquals(
            emptyList<String>(),
            reads.findAll(viewCode).map { it.value }.toList(),
            "the views never read a text back",
        )
        assertEquals(
            listOf("view.text"),
            reads
                .findAll(markdownCode)
                .map {
                    it.value
                }.toList(),
            "one read: the spans of the result",
        )
        assertFalse(
            markdownCode.contains("toString()") || markdownCode.contains("setText("),
            "Markwon sets the text from the source",
        )
        assertTrue(reads.containsMatchIn("val kept = words.text.toString()"), "a planted read-back passed")
    }

    private fun withoutComments(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*(//|import ).*$"""), "")

    private val caps =
        Regex(
            """\.take\(|\.takeLast\(|\.drop\(|\.substring\(0|maxLines|ellipsize|\.chunked\(|""" +
                """MAX_[A-Z_]*(LEN|CHARS|LINES|NODES|DEPTH)""",
        )

    @Test
    fun `the helper and the views add no length, depth or element cap`() {
        assertEquals(emptyList<String>(), listOf(views, markdown).filter { caps.containsMatchIn(it) })
        assertTrue(caps.containsMatchIn("text.take(10_000)"), "a planted take passed")
        assertTrue(caps.containsMatchIn("textView.maxLines = 40"), "a planted maxLines passed")
    }

    @Test
    fun `the helper carries no colour or size literal, every look value is a token`() {
        assertFalse(
            Regex(
                """Color\.|0x[0-9A-Fa-f]{6,8}|\bdp\b|\bsp\b|parseColor""",
            ).containsMatchIn(markdown),
        )
    }

    @Test
    fun `no chat text reaches a log line`() {
        assertFalse(Regex("""Log\.|println|\.line\(|Timber""").containsMatchIn(markdown + views))
    }
}
