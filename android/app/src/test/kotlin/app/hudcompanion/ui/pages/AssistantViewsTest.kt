// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** T1.384c1 (PS-30 list views): the glyph shapes as data, and the parts of the views no JVM rig can run. */
class AssistantViewsTest {
    private val unit = 0f..1f

    @Test
    fun `every point of every glyph lies inside its box`() {
        GlyphShape.all().forEach { assertTrue(it.x in unit && it.y in unit, "$it") }
        val ring = GlyphShape.ALERT_CENTER
        val reach = GlyphShape.ALERT_RADIUS
        assertTrue(ring.x - reach >= 0f && ring.x + reach <= 1f && ring.y - reach >= 0f && ring.y + reach <= 1f)
    }

    @Test
    fun `the paper plane points right, its tip is the right-most point and sits on the middle line`() {
        val plane = GlyphShape.PLANE
        assertEquals(4, plane.size)
        val tip = plane.maxBy { it.x }
        assertEquals(GlyphShape.MID, tip.y)
        assertEquals(1, plane.count { it.x == tip.x })
        assertTrue(plane.first().y < plane.last().y, "the top wing is drawn first")
    }

    @Test
    fun `the speech bubble has a tail under its box and the alert mark is centred with the dot below the bar`() {
        val (corner, far) = GlyphShape.CHAT_BOX
        assertTrue(corner.x < far.x && corner.y < far.y)
        GlyphShape.CHAT_TAIL.forEach { assertTrue(it.y >= far.y, "the tail does not cross the box: $it") }
        assertTrue(GlyphShape.CHAT_TAIL.any { it.y > far.y })
        assertEquals(GlyphShape.ALERT_CENTER.x, GlyphShape.ALERT_BAR.first.x)
        assertTrue(GlyphShape.ALERT_BAR.second.y < GlyphShape.ALERT_DOT.y)
    }

    private val views = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/ui/pages/AssistantViews.kt").readText()

    @Test
    fun `the answer card copies on a long press and marks the clip sensitive for the preview`() {
        assertTrue(views.contains("setOnLongClickListener { copy(text) }"))
        assertTrue(views.contains("EXTRA_IS_SENSITIVE, true"))
    }

    @Test
    fun `the views take their words from resources and their sizes from the geometry, not from literals`() {
        val words = Regex("""R\.string\.app_assistant_(retry|empty|offline|sent|asked|answer)""").findAll(views)
        assertTrue(words.count() >= 6)
        assertTrue(views.contains("AssistantGeometry.MARKER_GAP_DP"))
        assertTrue(views.contains("refusalWordRes(why)"))
    }
}
