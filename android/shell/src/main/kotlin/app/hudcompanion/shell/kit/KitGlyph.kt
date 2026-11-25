// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View

/**
 * The glyphs of the kit's pixel icon set (spec 10 section 2 "Icons", UX-APP-127), each a [GlyphShape] of
 * [PixelGlyphs]: the one source of every icon of the phone app. A view takes one as a [GlyphView]; a screen that needs
 * an image (the quick row's tiles, the Brightness slider, a banner) takes it as a [drawable]. [rtl] is the form of a
 * right-to-left layout.
 */
public enum class KitGlyph(
    @get:JvmName("getShape") // reason: the render test reaches the internal shape by reflection under its plain name
    internal val shape: GlyphShape,
    private val rtl: GlyphShape? = null,
) {
    CHEVRON(PixelGlyphs.CHEVRON, PixelGlyphs.CHEVRON_RTL),
    CHECK(PixelGlyphs.CHECK),
    BACK(PixelGlyphs.BACK, PixelGlyphs.BACK.mirrored()),
    WARNING(PixelGlyphs.WARNING),

    // the four tabs of PS-20; the Assistant tab is the finch (UX-APP-127), ASSISTANT the speech bubble
    HOME(PixelGlyphs.HOME),
    ASSISTANT(PixelGlyphs.ASSISTANT),
    PLUGINS(PixelGlyphs.PLUGINS),
    SETTINGS(PixelGlyphs.SETTINGS),
    BIRD(PixelGlyphs.BIRD),
    BIRD_ATTENTION(PixelGlyphs.BIRD_ATTENTION),
    BIRD_LISTENING(PixelGlyphs.BIRD_LISTENING),
    BIRD_OFFLINE(PixelGlyphs.BIRD_OFFLINE),

    // the Home glasses tile and preview (PS-21, T1.383a): the pixel `glasses`
    EYEGLASSES(PixelGlyphs.GLASSES),

    // status and settings glyphs; BRIGHTNESS is the sun
    LINK(PixelGlyphs.LINK),
    LINK_OFF(PixelGlyphs.LINK_OFF),
    BATTERY(PixelGlyphs.BATTERY),
    INFO(PixelGlyphs.INFO),
    SCREENSHOT(PixelGlyphs.SCREENSHOT),
    BRIGHTNESS(PixelGlyphs.BRIGHTNESS),
    SILENT(PixelGlyphs.SILENT),
    POSITION(PixelGlyphs.POSITION),
    CASE(PixelGlyphs.CASE),
    BOLT(PixelGlyphs.BOLT),
    ERROR(PixelGlyphs.ERROR),
    HELP(PixelGlyphs.HELP),
    SYSTEM_UPDATE(PixelGlyphs.SYSTEM_UPDATE),
    CLOUD_OFF(PixelGlyphs.CLOUD_OFF),
    NOTIFICATIONS_OFF(PixelGlyphs.NOTIFICATIONS_OFF),

    // the To-do list tile of Home (operator 2026-11-15, variant B: two ticks with a line each)
    TODO(PixelGlyphs.TODO),

    // the Assistant top bar's Agents button (operator 2026-11-16: a button like a robot); redrawn by a data edit only
    ROBOT(PixelGlyphs.ROBOT),

    // the chat composer's mic (operator 2026-11-21, G1): outline = idle, filled = listening
    MIC(PixelGlyphs.MIC),

    // the chat's files (attachments sheet 3, 2026-11-22): the composer's paperclip and the file card's page
    ATTACH(PixelGlyphs.ATTACH),
    FILE(PixelGlyphs.FILE),

    // the x that removes a pending file chip (11 x 11, 16 dp box)
    CLOSE(PixelGlyphs.CLOSE),

    // the composer's expand and collapse (COMPOSER-EXPAND, spec section 7): two diagonal arrows out, and the same in
    EXPAND(PixelGlyphs.EXPAND),
    COLLAPSE(PixelGlyphs.COLLAPSE),

    // the chat composer's Send (operator 2026-11-22, I-118): the paper plane as pixels, outline form
    SEND(PixelGlyphs.SEND),

    // the file card's three dots that open its menu (attachments UX section 6, sheet 4 frame 1)
    MORE(PixelGlyphs.MORE),

    // the 11 x 11 pill glyphs (16 dp box)
    BATTERY16(PixelGlyphs.BATTERY16),
    CASE16(PixelGlyphs.CASE16),
    BOLT16(PixelGlyphs.BOLT16),

    // the angle fan (settings design of 2026-11-17): the head, 32 x 32 cells in the 48 dp box, and the 11 x 11 arrows
    // of its handle (16 dp box)
    HEAD_SIDE(PixelGlyphs.HEAD_SIDE),
    UPDOWN(PixelGlyphs.UPDOWN),
    ;

    /** True for a directional glyph: it has a right-to-left form. */
    public val mirrors: Boolean get() = rtl != null

    /** The form to draw in a layout that runs right to left ([rightToLeft]) or not. */
    @JvmName("shapeFor") // reason: the render test reaches it by reflection under its plain name
    internal fun shapeFor(rightToLeft: Boolean): GlyphShape = if (rightToLeft) rtl ?: shape else shape

    /**
     * The glyph as an image for a slot that takes a drawable (an `ImageView`, a slider, a banner), in [colour] (a tint
     * set on it later wins). It fills its bounds as the quick row's and the banners' icons always did: a cell is the
     * bounds' width over n (not rounded to a whole pixel, where a [GlyphView] draws whole-pixel cells in its own box),
     * the right-to-left form in a right-to-left layout; [KitGlyphDrawable.filled] draws the `on` form.
     */
    public fun drawable(
        style: KitStyle,
        colour: Int = style.iconTint,
    ): KitGlyphDrawable = KitGlyphDrawable(this, colour)
}

/** A [KitGlyph] drawn to fill the bounds it is given (their width over n per cell), unsmoothed. Decorative. */
public class KitGlyphDrawable internal constructor(
    private val glyph: KitGlyph,
    private val base: Int,
) : Drawable() {
    private val paint =
        Paint().apply {
            isAntiAlias = false
            style = Paint.Style.FILL
            color = base
        }
    private var rtl = false

    /** Draws the filled (`on`) form, otherwise the outline (`off`) form; a redraw follows. */
    public var filled: Boolean = false
        set(value) {
            field = value
            invalidateSelf()
        }

    /**
     * True: the cells are whole-pixel squares, floor(box / n) each, the grid centred in the bounds' smaller side, as a
     * [GlyphView] draws the set (the chat composer's Send, I-118); false (the default): a cell is the bounds' width
     * over n, fractional, as an image slot always drew it.
     */
    public var wholePixels: Boolean = false
        set(value) {
            field = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val area = bounds
        val shape = glyph.shapeFor(rtl)
        if (wholePixels) {
            drawWhole(canvas, shape, area)
            return
        }
        val squares = shape.fillSquares(filled, area.left.toFloat(), area.top.toFloat(), area.width().toFloat())
        for (square in squares) {
            canvas.drawRect(square.left, square.top, square.right, square.bottom, paint)
        }
    }

    /** The cells of [shape] as [GlyphView] draws them, in the square of the smaller side of [area], centred in it. */
    private fun drawWhole(
        canvas: Canvas,
        shape: GlyphShape,
        area: Rect,
    ) {
        val box = minOf(area.width(), area.height())
        val left = (area.left + (area.width() - box) / 2).toFloat()
        val top = (area.top + (area.height() - box) / 2).toFloat()
        for (run in shape.inkRuns(filled, box)) {
            canvas.drawRect(left + run.left, top + run.top, left + run.right, top + run.bottom, paint)
        }
    }

    override fun setTintList(tint: ColorStateList?) {
        paint.color = tint?.getColorForState(state, tint.defaultColor) ?: base
        invalidateSelf()
    }

    override fun onLayoutDirectionChanged(layoutDirection: Int): Boolean {
        rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
