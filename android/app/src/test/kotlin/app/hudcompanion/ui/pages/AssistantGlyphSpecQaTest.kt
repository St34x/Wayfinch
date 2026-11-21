// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import app.hudcompanion.uitokens.generated.Stroke
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * T1.384c QA: the glyphs of PS-30 as the spec draws them (send 24, chat 48, alert 16, each inside its box with its
 * stroke) and what no JVM rig can run of the views, pinned in the source (no Robolectric here; nothing mounts the
 * views before T1.384c2).
 */
class AssistantGlyphSpecQaTest {
    private val stroke = Stroke.Phone.MEDIUM_DP.toDouble()
    private val eps = 1e-4f

    private fun inside(
        point: GlyphPoint,
        box: Int,
        pad: Double,
    ): Boolean {
        val x = point.x * box
        val y = point.y * box
        return x - pad >= -eps && x + pad <= box + eps && y - pad >= -eps && y + pad <= box + eps
    }

    @Test
    fun `the paper plane is a filled shape inside the 24 box, centred, symmetric about the middle line`() {
        val plane = GlyphShape.PLANE
        assertTrue(plane.all { inside(it, AssistantGeometry.SEND_GLYPH_DP, 0.0) }, "$plane")
        val width = plane.maxOf { it.x } - plane.minOf { it.x }
        val height = plane.maxOf { it.y } - plane.minOf { it.y }
        assertTrue(width >= 0.7f && height >= 0.7f, "the plane fills most of its box: $width x $height")
        assertTrue(abs((plane.maxOf { it.x } + plane.minOf { it.x }) / 2 - GlyphShape.MID) < 0.1f)
        assertTrue(abs((plane.maxOf { it.y } + plane.minOf { it.y }) / 2 - GlyphShape.MID) < 0.1f)
        assertEquals(1f, plane[0].y + plane[2].y, eps, "the two wings mirror about the middle line")
        assertEquals(plane[0].x, plane[2].x, eps)
        assertEquals(GlyphShape.MID, plane[1].y, "tip")
        assertEquals(GlyphShape.MID, plane[3].y, "notch")
        assertTrue(plane[3].x > plane[0].x && plane[3].x < plane[1].x, "the notch lies between the wings and the tip")
    }

    @Test
    fun `the speech bubble with its stroke stays inside the 48 box and its tail hangs from the bottom edge`() {
        val (from, to) = GlyphShape.CHAT_BOX
        val box = AssistantGeometry.EMPTY_ICON_DP
        val points = listOf(from, to) + GlyphShape.CHAT_TAIL
        assertTrue(points.all { inside(it, box, stroke / 2) }, "stroke included: $points")
        assertTrue(to.x - from.x >= 0.7f, "wide enough to read as a bubble")
        val tail = GlyphShape.CHAT_TAIL
        assertEquals(to.y, tail.first().y, eps, "the tail starts on the bottom edge")
        assertEquals(to.y, tail.last().y, eps, "and comes back to it")
        assertTrue(tail.all { it.x > from.x && it.x < to.x }, "the tail is under the box, not past its sides")
        assertTrue(tail.maxOf { it.y } > to.y, "the tail points down")
        assertTrue(abs((from.x + to.x) / 2 - GlyphShape.MID) < 0.1f)
        assertTrue(GlyphShape.CHAT_CORNER * 2 < to.x - from.x && GlyphShape.CHAT_CORNER * 2 < to.y - from.y)
    }

    @Test
    fun `the alert mark with its stroke stays inside the 16 box and its bar and dot are inside the ring and apart`() {
        val box = AssistantGeometry.MARKER_ICON_DP
        val c = GlyphShape.ALERT_CENTER
        val ring = GlyphShape.ALERT_RADIUS * box
        assertTrue(ring * 2 >= 0.7f * box, "the ring fills most of the box")
        assertTrue((c.x * box) - ring - stroke / 2 >= -eps && (c.x * box) + ring + stroke / 2 <= box + eps)
        assertTrue((c.y * box) - ring - stroke / 2 >= -eps && (c.y * box) + ring + stroke / 2 <= box + eps)
        val marks = GlyphShape.ALERT_BAR.toList() + GlyphShape.ALERT_DOT
        assertTrue(marks.all { inside(it, box, stroke / 2) }, "$marks")
        val clearance = ring - stroke / 2
        marks.forEach {
            val dx = (it.x - c.x) * box
            val dy = (it.y - c.y) * box
            assertTrue(hypot(dx.toDouble(), dy.toDouble()) + stroke / 2 <= clearance, "inside the ring: $it")
        }
        val gap = (GlyphShape.ALERT_DOT.y - GlyphShape.ALERT_BAR.second.y) * box
        assertTrue(gap > stroke, "the dot does not touch the bar: gap $gap dp, stroke $stroke dp")
        assertEquals(c.x, GlyphShape.ALERT_DOT.x, eps)
        assertEquals(c.x, GlyphShape.ALERT_BAR.first.x, eps)
        assertEquals(c.x, GlyphShape.ALERT_BAR.second.x, eps)
        assertTrue(GlyphShape.ALERT_BAR.first.y < GlyphShape.ALERT_BAR.second.y, "the bar is drawn downwards")
    }

    @Test
    fun `there are 13 named points in all and every one is a fraction in 0 to 1`() {
        val all = GlyphShape.all()
        assertEquals(13, all.size)
        assertTrue(all.all { it.x in 0f..1f && it.y in 0f..1f })
    }

    // ---- what the JVM cannot run of the views, pinned in the source ----

    private fun code(name: String): String {
        val raw = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/$name").readText()
        return raw.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
    }

    private val views = code("AssistantViews.kt")
    private val glyph = code("AssistantGlyph.kt")

    private fun between(
        text: String,
        from: String,
        to: String,
    ) = text.substringAfter(from).substringBefore(to)

    @Test
    fun `neither file holds a word or a dp number, no string literal, no Log or Toast, no px of a bare number`() {
        val literal = Regex("\"(?:[^\"\\\\\n]|\\\\.)+\"")
        assertEquals(emptyList<String>(), literal.findAll(views + glyph).map { it.value }.toList())
        listOf("Log.", "println", "Toast", "Timber", "System.out", "printStackTrace").forEach {
            assertFalse(views.contains(it) || glyph.contains(it), "[$it]")
        }
        assertEquals(emptyList<String>(), Regex("""px\(\s*\d""").findAll(views + glyph).map { it.value }.toList())
    }

    @Test
    fun `a long press copies the answer text, marks the clip sensitive before it is set, labels it with nothing`() {
        val copy = views.substringAfter("private fun copy(")
        assertEquals(1, Regex("""setOnLongClickListener""").findAll(views).count(), "only the answer card has one")
        assertTrue(between(views, "fun answerCard(", "fun marker(").contains("setOnLongClickListener { copy(text) }"))
        assertTrue(copy.contains("ClipData.newPlainText(\"\", text)"), "an empty label: no text in the label")
        val sensitive = copy.indexOf("EXTRA_IS_SENSITIVE, true")
        val set = copy.indexOf("setPrimaryClip(clip)")
        assertTrue(sensitive in 0 until set, "the flag is on the clip before the clip is set")
        assertEquals(1, Regex("""setPrimaryClip""").findAll(views).count())
        assertTrue(copy.contains("return true"), "the long press is consumed")
        assertFalse(between(views, "fun bubble(", "fun answerCard(").contains("Click"), "a bubble has no tap or press")
        assertFalse(between(views, "fun marker(", "fun empty(").contains("setPrimaryClip"))
    }

    @Test
    fun `Retry exists only in the Not sent branch, takes its label from the resource and calls onRetry`() {
        val marker = between(views, "fun marker(", "fun offlineCaption(")
        val sent = between(marker, "AssistantMarker.Sent ->", "is AssistantMarker.NotSent")
        val notSent = marker.substringAfter("is AssistantMarker.NotSent")
        assertFalse(sent.contains("KitButton") || sent.contains("retry"), "Sent has no Retry")
        assertTrue(notSent.contains("R.string.app_assistant_retry"))
        assertTrue(notSent.contains("KitAction(KitButtonSpec(label, KitButtonStyle.TEXT), onRetry)"))
        assertEquals(1, Regex("""KitButton\(""").findAll(views).count())
        assertEquals(1, Regex("""onRetry\)""").findAll(views).count(), "handed on once, as the action")
    }

    @Test
    fun `colours by role, Not sent in critical with the alert glyph, Sent and the offline and empty words in muted`() {
        val marker = between(views, "fun marker(", "fun offlineCaption(")
        val notSent = marker.substringAfter("is AssistantMarker.NotSent")
        assertTrue(notSent.contains("AssistantGlyph.Kind.ALERT") && notSent.contains("MARKER_ICON_DP"))
        assertEquals(2, Regex("""style\.critical""").findAll(notSent).count(), "icon and words")
        assertTrue(between(marker, "AssistantMarker.Sent ->", "is AssistantMarker.NotSent").contains("style.muted"))
        assertTrue(between(views, "fun offlineCaption(", "fun empty(").contains("caption(style.muted)"))
        val empty = between(views, "fun empty(", "private fun notSent(")
        assertTrue(empty.contains("KitEmptyState(") && !empty.contains("AssistantGlyph"))
        assertFalse(empty.contains("EMPTY_ICON_DP") || empty.contains("KitButton"), "no picture, no button")
        val words = Regex("""R\.string\.app_assistant_empty_(title|body)""").findAll(empty).count()
        assertEquals(2, words)
        assertTrue(between(views, "fun bubble(", "fun answerCard(").contains("setColor(style.surfaceVariant)"))
    }

    @Test
    fun `the bubble is padded 12 and 8, the card 16 all round, the marker 4 above, with the geometry constants`() {
        val bubble = between(views, "fun bubble(", "fun answerCard(")
        assertTrue(bubble.contains("setPadding(side, vertical, side, vertical)"), "left, top, right, bottom")
        assertTrue(bubble.contains("val side = style.px(AssistantGeometry.BUBBLE_SIDE_DP)"))
        assertTrue(bubble.contains("val vertical = style.px(AssistantGeometry.BUBBLE_VERTICAL_DP)"))
        assertTrue(bubble.contains("cornerRadius = style.px(AssistantGeometry.BUBBLE_RADIUS_DP).toFloat()"))
        assertTrue(bubble.contains("maxWidth = style.px(AssistantGeometry.bubbleMaxDp(contentDp))"))
        assertTrue(bubble.contains("screenWidthDp - 2 * Space.Phone.MARGIN_DP"), "the width less both margins")
        val card = between(views, "fun answerCard(", "fun marker(")
        assertTrue(card.contains("val pad = style.px(Space.Phone.MARGIN_DP)"), "Card pads 16 left and right itself")
        assertTrue(card.contains("words.setPadding(0, pad, 0, pad)"), "and the words add 16 above and below")
        assertTrue(card.contains("Card(context, style)"))
        val marker = between(views, "fun marker(", "fun offlineCaption(")
        assertTrue(marker.contains("setPadding(0, style.px(AssistantGeometry.MARKER_GAP_DP), 0, 0)"))
        assertTrue(marker.contains("Gravity.END"), "end-aligned")
    }

    @Test
    fun `every glyph is decorative, send is filled and the other two are stroked`() {
        assertTrue(glyph.contains("importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO"))
        assertTrue(glyph.contains("if (kind == Kind.SEND) Paint.Style.FILL else Paint.Style.STROKE"))
        assertTrue(glyph.contains("Stroke.Phone.MEDIUM_DP"))
        val kinds = AssistantGlyph.Kind.entries.map { it.name }
        assertEquals(setOf("SEND", "CHAT", "ALERT"), kinds.toSet())
    }

    @Test
    fun `agent text reaches a view only as plain text, set as text or as a format argument, never parsed`() {
        assertFalse(views.contains("Html.") || views.contains("fromHtml") || views.contains("Linkify"))
        assertFalse(views.contains("setTextIsSelectable") || views.contains("autoLink"))
        assertFalse(views.contains("Spanned") || views.contains("SpannableString"))
    }
}
