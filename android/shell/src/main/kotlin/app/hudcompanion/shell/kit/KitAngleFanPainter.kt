// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.roundToInt

/** What a frame of the fan shows besides its geometry: the [angle], whether the handle is [dragging] or [focused]. */
internal data class FanFrame(
    val angle: Int,
    val dragging: Boolean,
    val focused: Boolean,
)

/** The one paint of the fan and the few shapes it draws with: lines, ovals, boxes, centred text, glyphs. */
internal class FanInk {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun fill(colour: Int) {
        paint.reset()
        paint.isAntiAlias = true
        paint.color = colour
    }

    fun stroke(
        colour: Int,
        width: Float,
    ) {
        fill(colour)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
    }

    fun line(
        canvas: Canvas,
        from: FanPoint,
        to: FanPoint,
        look: Pair<Int, Float>,
    ) {
        stroke(look.first, look.second)
        canvas.drawLine(from.x, from.y, to.x, to.y, paint)
    }

    fun oval(
        g: FanGeometry,
        r: Float,
    ): RectF = RectF(g.pivotX - r, g.pivotY - r, g.pivotX + r, g.pivotY + r)

    fun box(
        centre: FanPoint,
        width: Float,
        height: Float,
    ): RectF = RectF(centre.x - width / 2, centre.y - height / 2, centre.x + width / 2, centre.y + height / 2)

    fun centred(
        canvas: Canvas,
        text: CharSequence,
        at: FanPoint,
        on: Paint,
    ) {
        val line = text.toString()
        canvas.drawText(line, at.x - on.measureText(line) / 2, at.y - (on.descent() + on.ascent()) / 2, on)
    }

    fun glyph(
        canvas: Canvas,
        drawable: KitGlyphDrawable,
        at: FanPoint,
        size: Float,
    ) {
        drawable.setBounds(at.x.roundToInt(), at.y.roundToInt(), (at.x + size).roundToInt(), (at.y + size).roundToInt())
        drawable.draw(canvas)
    }
}

/**
 * Draws a [KitAngleFan] (design settings-subpages section 4, E2 anatomy A to I), back to front: the zone fill I, the
 * dashed angle arc E, the 0 degree line B, the arc C and the far edge, the ticks and labels D, the call-out F, the
 * handle line, the head A, the handle G (its focus ring first) and the value H. Every colour is a [KitStyle] role (the
 * zone: [FanColours]), every size a [FanDp] token scaled by the [FanGeometry].
 */
internal class FanPainter(
    private val style: KitStyle,
    private val spec: KitAngleFanSpec,
) {
    private val ink = FanInk()
    private val path = Path()
    private val label = text(KitGeometry.FAN_LABEL_SP, style.muted)
    private val value = text(KitGeometry.FAN_VALUE_SP, style.onSurface)
    private val head = KitGlyph.HEAD_SIDE.drawable(style, style.iconTint)
    private val arrows = KitGlyph.UPDOWN.drawable(style, style.accent)
    private val captionLinePx = style.spPx(KitGeometry.FAN_LABEL_LINE_SP).toFloat()

    /** The height of a value label's line, in pixels (the title line at this font scale). */
    val titleLinePx: Float = style.spPx(KitGeometry.FAN_VALUE_LINE_SP).toFloat()

    private fun text(
        sp: Int,
        colour: Int,
    ): Paint {
        val size = style.spPx(sp).toFloat() // not inside `apply`: a Paint has a `style` of its own
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            color = colour
        }
    }

    /** Half the width of the widest value label over [ends], in pixels: the room the far edge's value needs. */
    fun valueHalfWidth(ends: IntRange): Float = ends.maxOf { value.measureText(spec.texts.value(it).toString()) } / 2

    fun draw(
        canvas: Canvas,
        g: FanGeometry,
        frame: FanFrame,
    ) {
        zone(canvas, g, frame.angle)
        guides(canvas, g, frame.angle)
        ticks(canvas, g)
        callout(canvas, g)
        ink.line(canvas, g.point(0f, 0f), g.handle(frame.angle), style.accent to g.dp * FanDp.ANGLE_LINE)
        ink.glyph(canvas, head, FanPoint(0f, g.headTop), g.scaled(FanDp.HEAD))
        handle(canvas, g, frame)
        ink.centred(canvas, spec.texts.value(frame.angle), g.value(frame.angle), value)
    }

    /** I: from the angle to the far edge, the pivot and the arc. */
    private fun zone(
        canvas: Canvas,
        g: FanGeometry,
        angle: Int,
    ) {
        path.reset()
        path.moveTo(g.pivotX, g.pivotY)
        path.arcTo(ink.oval(g, g.radius), -g.ends.last.toFloat(), (g.ends.last - angle).toFloat())
        path.close()
        ink.fill(FanColours.zone(style.night))
        canvas.drawPath(path, ink.paint)
    }

    /** E, B, C and the far edge: the dashed angle arc, the 0 degree line, the arc, the edge line. */
    private fun guides(
        canvas: Canvas,
        g: FanGeometry,
        angle: Int,
    ) {
        val inner = g.radius * FanRatio.ANGLE_ARC
        val dash = g.arc(inner, FanRatio.DASH_DEG)
        val thin = style.outline to g.scaled(FanDp.HAIRLINE)
        val bold = style.outline to g.scaled(FanDp.LINE)
        ink.stroke(thin.first, thin.second)
        ink.paint.pathEffect = DashPathEffect(floatArrayOf(dash, dash), 0f)
        canvas.drawArc(ink.oval(g, inner), 0f, -angle.toFloat(), false, ink.paint)
        val far = g.ends.last.toFloat()
        ink.line(canvas, g.point(0f, 0f), g.point(g.radius, 0f), bold)
        ink.stroke(bold.first, bold.second)
        canvas.drawArc(ink.oval(g, g.radius), -far, far - g.ends.first, false, ink.paint)
        ink.line(canvas, g.point(0f, 0f), g.point(g.radius, far), thin)
    }

    /** D: a tick and a label (`0°` above the 0 degree line, the far one under the edge) at every labelled angle. */
    private fun ticks(
        canvas: Canvas,
        g: FanGeometry,
    ) {
        val bold = style.outline to g.scaled(FanDp.LINE)
        for (angle in g.labelled(spec.labelStep)) {
            val inner = g.point(g.radius - g.scaled(FanDp.TICK), angle.toFloat())
            ink.line(canvas, inner, g.point(g.radius, angle.toFloat()), bold)
            val ray = if (angle == g.ends.last) angle - FanRatio.EDGE_LABEL_DEG else angle
            val at = g.point(g.radius - g.scaled(FanDp.LABEL_IN), ray.toFloat())
            val lift = if (angle == g.ends.first) captionLinePx / 2 + g.scaled(FanDp.LINE) else 0f
            ink.centred(canvas, spec.texts.value(angle), FanPoint(at.x, at.y - lift), label)
        }
    }

    /** F: the zone's name over a hairline, left of the far edge. */
    private fun callout(
        canvas: Canvas,
        g: FanGeometry,
    ) {
        val from = FanPoint(g.pivotX + g.radius * FanRatio.CALLOUT_FROM, g.pivotY - g.radius * FanRatio.CALLOUT_UP)
        val to = FanPoint(g.pivotX + g.radius * FanRatio.CALLOUT_TO, from.y)
        ink.line(canvas, from, to, style.outline to g.scaled(FanDp.HAIRLINE))
        val x = from.x + g.scaled(FanDp.CALLOUT_INSET)
        canvas.drawText(spec.texts.zone.toString(), x, from.y - g.scaled(FanDp.CALLOUT_LIFT), label)
    }

    /** G: the focus ring around the 48 dp target, then the 24 x 32 handle with the arrows. */
    private fun handle(
        canvas: Canvas,
        g: FanGeometry,
        frame: FanFrame,
    ) {
        val at = g.handle(frame.angle)
        val radius = g.scaled(FanDp.HANDLE_RADIUS)
        val edge = g.scaled(FanDp.LINE)
        if (frame.focused) {
            ink.stroke(style.accent, edge)
            canvas.drawRoundRect(ink.box(at, g.scaled(FanDp.TARGET), g.scaled(FanDp.TARGET)), radius, radius, ink.paint)
        }
        val body = ink.box(at, g.scaled(FanDp.HANDLE_W), g.scaled(FanDp.HANDLE_H))
        ink.fill(if (frame.dragging) style.surfaceVariant else style.surface)
        canvas.drawRoundRect(body, radius, radius, ink.paint)
        ink.stroke(style.accent, edge)
        body.inset(edge / 2, edge / 2)
        canvas.drawRoundRect(body, radius, radius, ink.paint)
        val size = g.scaled(FanDp.HANDLE_ICON)
        ink.glyph(canvas, arrows, FanPoint(at.x - size / 2, at.y - size / 2), size)
    }
}
