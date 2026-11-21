// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Stroke

/** A point of a glyph as a fraction (0..1) of its box. */
internal data class GlyphPoint(
    val x: Float,
    val y: Float,
)

/** The shapes of the three glyphs as named fractions of the box, so no number is magic and the shapes are testable. */
internal object GlyphShape {
    const val MID = 0.5f
    const val CHAT_CORNER = 0.12f
    const val ALERT_RADIUS = 0.42f
    private const val EDGE = 0.1f
    private const val PLANE_TOP = 0.12f
    private const val PLANE_BOTTOM = 0.88f
    private const val PLANE_TIP = 0.95f
    private const val PLANE_NOTCH = 0.28f
    private const val CHAT_RIGHT = 0.9f
    private const val CHAT_TOP = 0.14f
    private const val CHAT_BOTTOM = 0.7f
    private const val TAIL_X = 0.3f
    private const val TAIL_END = 0.88f
    private const val BAR_TOP = 0.28f
    private const val BAR_BOTTOM = 0.56f
    private const val DOT_Y = 0.72f

    val PLANE =
        listOf(point(EDGE, PLANE_TOP), point(PLANE_TIP, MID), point(EDGE, PLANE_BOTTOM), point(PLANE_NOTCH, MID))
    val CHAT_BOX = point(EDGE, CHAT_TOP) to point(CHAT_RIGHT, CHAT_BOTTOM)
    val CHAT_TAIL = listOf(point(TAIL_X, CHAT_BOTTOM), point(TAIL_X, TAIL_END), point(MID, CHAT_BOTTOM))
    val ALERT_CENTER = point(MID, MID)
    val ALERT_BAR = point(MID, BAR_TOP) to point(MID, BAR_BOTTOM)
    val ALERT_DOT = point(MID, DOT_Y)

    /** Every point of every shape. */
    fun all(): List<GlyphPoint> = PLANE + CHAT_BOX.toList() + CHAT_TAIL + ALERT_CENTER + ALERT_BAR.toList() + ALERT_DOT

    private fun point(
        x: Float,
        y: Float,
    ) = GlyphPoint(x, y)
}

/**
 * The three drawn glyphs of PS-30 (the kit's pixel glyphs are internal to `:shell`): the paper plane of Send, the
 * speech bubble of the empty state and the alert mark of "Not sent". Decorative: the parent names the action. The
 * size is the one the parent lays it out with (a square).
 */
internal class AssistantGlyph(
    context: Context,
    style: KitStyle,
    private val kind: Kind,
    colour: Int,
) : View(context) {
    enum class Kind { SEND, CHAT, ALERT }

    private val ink =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colour
            strokeWidth = style.px(Stroke.Phone.MEDIUM_DP).toFloat()
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            this.style = if (kind == Kind.SEND) Paint.Style.FILL else Paint.Style.STROKE
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) = canvas.drawPath(pathIn(width.toFloat()), ink)

    private fun pathIn(s: Float): Path =
        Path().apply {
            when (kind) {
                Kind.SEND -> {
                    trace(GlyphShape.PLANE, s)
                    close()
                }

                Kind.CHAT -> {
                    val (from, to) = GlyphShape.CHAT_BOX
                    val corner = GlyphShape.CHAT_CORNER * s
                    addRoundRect(RectF(from.x * s, from.y * s, to.x * s, to.y * s), corner, corner, Path.Direction.CW)
                    trace(GlyphShape.CHAT_TAIL, s)
                }

                Kind.ALERT -> {
                    val c = GlyphShape.ALERT_CENTER
                    addCircle(c.x * s, c.y * s, GlyphShape.ALERT_RADIUS * s, Path.Direction.CW)
                    trace(GlyphShape.ALERT_BAR.toList(), s)
                    trace(listOf(GlyphShape.ALERT_DOT, GlyphShape.ALERT_DOT), s) // a zero-length line: a round dot
                }
            }
        }

    /** Moves to the first of [points] and draws a line to each next one, scaled by [s]. */
    private fun Path.trace(
        points: List<GlyphPoint>,
        s: Float,
    ) = points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * s, p.y * s) else lineTo(p.x * s, p.y * s) }
}
