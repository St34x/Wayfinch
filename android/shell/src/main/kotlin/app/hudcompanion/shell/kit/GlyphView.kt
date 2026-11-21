// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * A pixel glyph of the kit's icon set (T1.422; spec 10 section 2 "Icons", UX-APP-127), tinted with `icon_tint` or the
 * [color] given. The cells of the [GlyphShape] are drawn as whole-pixel squares without anti-aliasing: a cell is
 * floor(box px / n) pixels, the grid centred in the box (16 x 16 cells in the 24 dp box, 11 x 11 in the 16 dp box: the
 * default size is the glyph's own box). [filled] draws the `on` form (the selected tab of the bottom bar, PS-20: a
 * shape change, not colour alone), otherwise the `off` (outline) form. A directional glyph ([KitGlyph.mirrors]: the
 * back arrow, the chevron) draws its right-to-left form in an RTL layout. Decorative: hidden from accessibility; its
 * parent names the action.
 */
@Suppress("LongParameterList") // reason: [sizeDp] is the one optional extra (the 16 dp pill glyph, T1.383a)
internal class GlyphView(
    context: Context,
    style: KitStyle,
    private val glyph: KitGlyph,
    color: Int = style.iconTint,
    sizeDp: Int = glyph.shape.boxDp,
) : View(context) {
    /** Draws the filled (`on`) form; false draws the outline (`off`) form. */
    var filled: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    private val size = style.px(sizeDp)
    private val ink =
        Paint().apply {
            isAntiAlias = false
            this.style = Paint.Style.FILL
            this.color = color
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) = setMeasuredDimension(size, size)

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    /** Every inked cell as a whole-pixel square; a run of inked cells in a row is one rectangle. */
    override fun onDraw(canvas: Canvas) {
        val shape = glyph.shapeFor(layoutDirection == LAYOUT_DIRECTION_RTL)
        for (run in shape.inkRuns(filled, size)) {
            canvas.drawRect(run.left.toFloat(), run.top.toFloat(), run.right.toFloat(), run.bottom.toFloat(), ink)
        }
    }
}
