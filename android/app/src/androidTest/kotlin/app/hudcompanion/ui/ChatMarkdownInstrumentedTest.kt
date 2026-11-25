// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.MetricAffectingSpan
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.ui.pages.AssistantViews
import app.hudcompanion.ui.pages.ChatMarkdown
import app.hudcompanion.uitokens.generated.Type
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * The rendered chat Markdown on the emulator (API 36, no glasses): the spans Markwon core puts on a plain TextView, the
 * https-only link rule, the tap and the long press on a link, and the whole-text rendering of a very long answer. The
 * opener is a recording fake, so no browser starts.
 */
class ChatMarkdownInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val opened = mutableListOf<String>()
    private val markdown = ChatMarkdown(context, KitStyle(context)) { _, uri: Uri -> opened += uri.toString() }

    private fun <T> onMain(block: () -> T): T {
        val box = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { box.set(runCatching(block)) }
        return box.get().getOrThrow()
    }

    private fun render(source: String): TextView =
        onMain {
            TextView(context).also { markdown.show(it, source) }
        }

    private fun spans(view: TextView): List<Any> {
        val text = view.text as Spanned
        return text.getSpans(0, text.length, Any::class.java).toList()
    }

    private fun spanNames(view: TextView): Set<String> = spans(view).map { it.javaClass.simpleName }.toSet()

    private fun clickable(view: TextView): List<ClickableSpan> = spans(view).filterIsInstance<ClickableSpan>()

    @Test
    fun boldItalicsListsAndCodeShowAsSpansWithoutMarkers() {
        val view = render("a **b** c *i* _j_\n\n- one\n- two\n\n1. a\n2. b\n\n`x`\n\n```\nline1\n  line2\n```\n")
        val shown = view.text.toString()
        assertFalse(shown, shown.contains('*') || shown.contains('`') || shown.contains('_'))
        val names = spanNames(view)
        listOf("Strong", "Emphasis", "Bullet", "Ordered", "Code").forEach { part ->
            assertTrue("$part in $names", names.any { it.contains(part) })
        }
        assertTrue(shown, shown.contains("line1\n  line2"))
    }

    @Test
    fun onlyHttpsLinksAreClickableAndNothingOpensOnRender() {
        val dead =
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
                "[x](https:no-host)",
                "[x](https://)",
                "see https://example.org bare",
            )
        dead.forEach { assertEquals(it, 0, clickable(render(it)).size) }
        listOf("[docs](https://example.org)", "<https://example.org>", "[SITE](HTTPS://EXAMPLE.ORG)").forEach {
            assertEquals(it, 1, clickable(render(it)).size)
        }
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun aTapOnAnHttpsLinkOpensItsDestinationExactlyOnce() {
        val view = render("[site](https://example.org/a?b=1)")
        onMain { clickable(view).single().onClick(view) }
        assertEquals(listOf("https://example.org/a?b=1"), opened)
    }

    @Test
    fun aLongPressOnALinkOpensNothingAndAShortTapOpensIt() {
        val view = render("[docs](https://example.org)")
        onMain {
            // a view with no parent has no layout params, which the selection a touch sets reads while it resizes
            view.layoutParams = ViewGroup.LayoutParams(LONG_PRESS_WIDTH_PX, ViewGroup.LayoutParams.WRAP_CONTENT)
            val exactly = View.MeasureSpec.makeMeasureSpec(LONG_PRESS_WIDTH_PX, View.MeasureSpec.EXACTLY)
            view.measure(exactly, View.MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        val x = view.layout.getPrimaryHorizontal(2) + view.totalPaddingLeft
        val y = view.layout.getLineTop(0) + view.totalPaddingTop + 2f
        val held = ViewConfiguration.getLongPressTimeout() + 300L
        touch(view, x, y, held)
        assertEquals("a long press follows no link", emptyList<String>(), opened)
        touch(view, x, y, 40L)
        assertEquals(listOf("https://example.org"), opened)
    }

    private fun touch(
        view: TextView,
        x: Float,
        y: Float,
        pressMs: Long,
    ) {
        val down = SystemClock.uptimeMillis()
        onMain {
            view.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(down, down + pressMs, MotionEvent.ACTION_UP, x, y, 0))
        }
    }

    @Test
    fun imagesAndRawHtmlLeaveNoImageSpanNoLinkAndNoRequest() {
        val cases =
            listOf(
                "![pixel](https://tracker.example.org/p.png?u=1)",
                "![chart](data:image/png;base64,iVBORw0KGgo=)",
                "<script>alert(1)</script>",
                "<img src=\"https://tracker.example.org/p.png\">",
                "<a href=\"intent://x#Intent;end\">tap</a>",
                "<b>x</b>",
                "<div>\nblock\n</div>",
            )
        cases.forEach { source ->
            val view = render(source)
            assertEquals(source, 0, clickable(view).size)
            val names = spanNames(view)
            assertFalse("$source $names", names.any { it.contains("Image") || it.contains("Drawable") })
        }
        assertTrue(
            render("![pixel](https://tracker.example.org/p.png)").text.toString().let {
                it.isEmpty() ||
                    it.contains("pixel")
            },
        )
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun codeShowsMarkupAndLinksLiterally() {
        val inline = render("`**x** [a](https://example.org)`")
        assertEquals(0, clickable(inline).size)
        assertTrue(inline.text.toString().contains("**x** [a](https://example.org)"))
        val fenced = render("```\n<img src=https://example.org/i.png>\n[a](intent://x)\n**y**\n```")
        assertEquals(0, clickable(fenced).size)
        assertTrue(fenced.text.toString().contains("[a](intent://x)"))
    }

    @Test
    fun anAnswerOfTwoHundredThousandCharactersRendersWhole() {
        val unit = "**b** *i* `c` [a](https://example.org) <b>x</b>\n\n- l\n\n```\nf\n```\n\n"
        val source = unit.repeat(200_000 / unit.length) + "THE-END"
        val view = render(source)
        assertTrue(
            view.text
                .toString()
                .trimEnd()
                .endsWith("THE-END"),
        )
        assertTrue(view.text.length > 20_000)
    }

    @Test
    fun listsNestThreeAndFiftyDeepWithoutACrash() {
        val three = render("- a\n  1. b\n     - c")
        assertTrue(three.text.toString().contains("c"))
        val fifty = render((0 until 50).joinToString("\n") { "${"  ".repeat(it)}- level $it" })
        assertTrue(fifty.text.toString().contains("level 49"))
    }

    private fun paintOf(
        view: TextView,
        kind: String,
    ): TextPaint =
        TextPaint().also { paint ->
            val span = spans(view).single { it.javaClass.simpleName == kind } as MetricAffectingSpan
            span.updateDrawState(paint)
        }

    @Test
    fun linksAreAccentUnderlinedAndCodeIsMonospaceOnTheSurfaceTokens() {
        val style = KitStyle(context)
        val source = "[docs](https://example.org) and `x`\n\n```\nblock\n```\n"
        val card = render(source)
        val link = TextPaint().also { clickable(card).single().updateDrawState(it) }
        assertEquals(style.accent, link.color)
        assertTrue(link.isUnderlineText)
        val inline = paintOf(card, "CodeSpan")
        assertEquals(style.surfaceVariant, inline.bgColor)
        assertEquals(Typeface.MONOSPACE, inline.typeface)
        assertEquals(style.spPx(Type.Phone.MONO_SP).toFloat(), inline.textSize)
        assertEquals(Typeface.MONOSPACE, paintOf(card, "CodeBlockSpan").typeface)
        val bubble = onMain { TextView(context).also { markdown.show(it, source, inBubble = true) } }
        assertEquals(style.surfaceWell, paintOf(bubble, "CodeSpan").bgColor)
    }

    @Test
    fun aBareAddressStaysPlainText() {
        val view = render("see https://example.org/bare now")
        assertEquals(0, clickable(view).size)
        assertEquals("see https://example.org/bare now", view.text.toString())
    }

    @Test
    fun aTextWithoutMarkupStaysAPlainView() {
        val view = render("Hello there, 2 + 2 = 4.")
        assertEquals("Hello there, 2 + 2 = 4.", view.text.toString())
        assertNull(view.movementMethod)
        assertFalse(view.isClickable)
        assertEquals(0, clickable(view).size)
    }

    private fun themedContext(night: Boolean): Context {
        val mode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val config = Configuration(context.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        return context.createConfigurationContext(config)
    }

    private fun sheetOf(night: Boolean): Bitmap =
        onMain {
            val themed = themedContext(night)
            val style = KitStyle(themed)
            val views = AssistantViews(themed, style)
            val gap = style.px(SHEET_GAP_DP)
            val column = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL }
            column.setBackgroundColor(style.background)
            column.setPadding(gap, gap, gap, gap)
            val end = LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }
            column.addView(views.bubble(SHEET_QUESTION), end)
            val full = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = gap }
            column.addView(views.answerCard(SHEET_ANSWER), full)
            val width = (SHEET_WIDTH_DP * context.resources.displayMetrics.density).toInt()
            column.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.UNSPECIFIED,
            )
            column.layout(0, 0, column.measuredWidth, column.measuredHeight)
            Bitmap.createBitmap(column.measuredWidth, column.measuredHeight, Bitmap.Config.ARGB_8888).also {
                column.draw(Canvas(it))
            }
        }

    /** The UI-5 sheet input: the real bubble and card in daylight and midnight, as base64 lines in the test output. */
    @Test
    fun theChatLooksAsSpecifiedInDaylightAndMidnight() {
        listOf("day" to false, "night" to true).forEach { (name, night) ->
            val shot = sheetOf(night)
            val bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
            val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
            text.chunked(SHOT_CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
            println("$SHOT_TAG $name end ${text.length}")
            assertTrue(shot.width > 0 && shot.height > 0)
        }
    }

    private companion object {
        const val SHOT_TAG = "MD2SHOT"
        const val LONG_PRESS_WIDTH_PX = 1000
        const val SHOT_CHUNK = 3000
        const val PNG_QUALITY = 100
        const val SHEET_WIDTH_DP = 412
        const val SHEET_GAP_DP = 16
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val SHEET_QUESTION = "How do I show **bold**, *italics* and `code` here?"
        const val SHEET_ANSWER =
            "Here is **bold**, *italics* and a [docs link](https://example.org/docs).\n\n" +
                "- first item\n- second item with `inline code`\n\n1. one\n2. two\n\n" +
                "```\nfun main() {\n    println(\"hi\")\n}\n```\n\n" +
                "A bare address stays plain: https://example.org/bare"
    }
}
