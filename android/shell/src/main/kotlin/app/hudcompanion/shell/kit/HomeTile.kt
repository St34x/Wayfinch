// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import kotlin.math.ceil

/**
 * The ONE template of every tile of the Home grid below the mirror (operator 2026-11-15): the glasses tile
 * ([StatusCard]), every plugin tile ([PluginTile]) and the small tiles of the quick row ([KitQuickTile]) are this class
 * with other slots filled; none has a layout of its own. The slots: the [iconView] (24 dp), the one text line
 * ([lineView]: a plugin's title or a state), an optional [trailingView] (the chevron) at the end of the icon's row and
 * the optional right-side value text ([showValues], the battery lines). One set of tokens ([KitGeometry] `TILE_*`):
 * the content block (icon, 4 dp, the text line) sits 12 from the start edge, centred between the 8 dp top and bottom
 * insets, so in tiles of one height the icon and the text line stand at the same place in every tile. The end inset is
 * 12, or 16 (the card padding, the distance of the row banner's chevron) when there is a trailing glyph.
 *
 * Layouts: STACKED (the icon over the text line, the values, if any, end-aligned beside them 8 apart) while it fits;
 * FLOW (the icon beside the text line, the values below in one wrapping line, padding 12) only when values are shown
 * and the stacked form does not fit, or when [stackedWithoutValues] is false and there are none. Nothing is clipped or
 * dropped; the tile grows. A tile in a half row keeps the height of the Brightness tile ([halfRow]). The stacked form
 * has one named variant, [centered] (the square quick-control tiles, operator 2026-11-16): the same block, centred
 * horizontally between two equal insets instead of standing at the start edge.
 */
public open class HomeTile(
    context: Context,
    protected val style: KitStyle,
    public val iconView: View?,
    hasTrailing: Boolean,
) : LinearLayout(context) {
    /** One value text of the right side: the visible [text] and [low] (the `critical` colour, nothing else). */
    public class Value(
        public val text: CharSequence,
        public val low: Boolean,
    )

    /** True in the half row (the tile keeps the Brightness-tile height); false in the one-column mode. */
    public var halfRow: Boolean = true

    /**
     * Whether a tile with no value text is stacked (true, the template) or flows (the glasses tile, by its spec: with
     * no battery line the glyph stands beside the state).
     */
    protected open val stackedWithoutValues: Boolean = true

    /** True while the flow layout stands (the stacked form does not fit). */
    public var flowing: Boolean = false
        private set

    public val lineView: TextView = valueLine(style.onSurface)
    public val trailingView: View? = if (hasTrailing) GlyphView(context, style, KitGlyph.CHEVRON) else null

    private var arranged = false
    private val start = LinearLayout(context)
    private val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val block = BatteryBlock(context, style.px(Space.Phone.SM_DP))
    private val gap = style.px(Space.GROUP_DP)
    private val side = style.px(KitGeometry.TILE_SIDE_DP)
    private val vertical = style.px(KitGeometry.TILE_VERTICAL_DP)
    private val textGap = style.px(KitGeometry.TILE_TEXT_GAP_DP)
    private val iconPx = style.px(KitGeometry.ICON_DP)

    /**
     * The block's inset from the end edge: 12, or 16 (the card padding, the distance of the row banner's chevron) with
     * a trailing glyph. The small quick tile keeps its 8 dp (T1.413), so its one-word label fits at font 130 %.
     */
    protected open val endInsetDp: Int
        get() = if (trailingView != null) KitGeometry.CARD_PADDING_DP else KitGeometry.TILE_SIDE_DP

    /**
     * The one named variant of the stacked layout (operator 2026-11-16, the square quick-control tiles): the icon
     * centred over the label, both centred between two equal insets of [endInsetDp], the group centred vertically
     * (the tile's own gravity). False (the template): the block stands at the start edge. Constant per tile class.
     */
    protected open val centered: Boolean = false

    /** The value texts shown, one per line, in the order given. */
    public val lineViews: List<TextView>
        get() = (0 until block.childCount).map { block.getChildAt(it) as TextView }

    init {
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        head.addView(View(context), LayoutParams(0, 1, if (centered) 0f else 1f))
        trailingView?.let { head.addView(it, LayoutParams(WRAP, WRAP)) }
        if (centered) {
            head.gravity = Gravity.CENTER
            lineView.gravity = Gravity.CENTER_HORIZONTAL
        }
        block.visibility = View.GONE
        setCard(style.surface, style.outlineVariant, ripple = true)
        arrange(flow = false)
    }

    /** The card of every tile: [fill], a hairline [edge] (0 = none), radius 12, the press ripple and the focus ring. */
    protected fun setCard(
        fill: Int,
        edge: Int,
        ripple: Boolean,
    ) {
        val radius = style.px(KitGeometry.CARD_RADIUS_DP).toFloat()
        val shape =
            GradientDrawable().apply {
                setColor(fill)
                cornerRadius = radius
                if (edge != 0) setStroke(style.px(Component.Card.OUTLINE_DP), edge)
            }
        val mask = GradientDrawable().apply { cornerRadius = radius }.apply { setColor(style.surface) }
        background = if (ripple) style.ripple(shape, mask) else shape
        foreground = style.focusRing(radius)
    }

    /** The least height of the tile at [widthPx]: the half-row height, or one touch target in the one-column mode. */
    protected open fun leastHeightPx(widthPx: Int): Int =
        if (halfRow) {
            KitGeometry.tileMinHeightPx(widthPx, style.px(Space.GROUP_DP))
        } else {
            style.px(KitGeometry.TILE_FULL_MIN_DP)
        }

    /** Shows the right-side value texts [values] (none: nothing). */
    public fun showValues(values: List<Value>) {
        block.removeAllViews()
        values.forEach { value ->
            val view = valueLine(if (value.low) style.critical else style.onSurface).apply { text = value.text }
            block.addView(view, LayoutParams(WRAP, WRAP))
        }
        block.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
        requestLayout()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val least = leastHeightPx(width)
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        arrange(flow = flowWanted(if (unbounded) Int.MAX_VALUE else width - 2 * side, least))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (measuredHeight < least) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(least, MeasureSpec.EXACTLY))
        }
    }

    private fun flowWanted(
        innerWidth: Int,
        least: Int,
    ): Boolean =
        when {
            trailingView != null -> false
            lineViews.isEmpty() -> !stackedWithoutValues
            else -> !splitFits(innerWidth, least)
        }

    /** True while the stacked layout with values beside it fits the [innerWidth] (and, in a half row, the [least]). */
    private fun splitFits(
        innerWidth: Int,
        least: Int,
    ): Boolean {
        val lines = lineViews
        val needed = maxOf(iconPx, textWidth(lineView)) + gap + lines.maxOf(::textWidth)
        val startHeight = iconPx + textGap + lineView.lineHeight
        val content = maxOf(startHeight, lines.sumOf { it.lineHeight })
        val limit = if (halfRow) least - 2 * vertical else Int.MAX_VALUE
        return KitGeometry.tileSplitFits(innerWidth, needed, content, limit)
    }

    /** Sets the stacked ([flow] false) or the flow layout; a no-op while it already stands. */
    private fun arrange(flow: Boolean) {
        if (arranged && flow == flowing) return
        arranged = true
        flowing = flow
        start.removeAllViews()
        (iconView?.parent as? ViewGroup)?.removeView(iconView)
        if (flow) arrangeFlow() else arrangeStacked()
        block.flowing = flow
    }

    /** Stacked: the icon's row (icon, trailing glyph at the end) over the text line; the values beside, end-aligned. */
    private fun arrangeStacked() {
        orientation = HORIZONTAL
        val end = style.px(endInsetDp)
        setPaddingRelative(if (centered) end else side, vertical, end, vertical)
        iconView?.let { head.addView(it, 0, LayoutParams(iconPx, iconPx)) }
        start.orientation = VERTICAL
        start.gravity = Gravity.START
        start.addView(head, LayoutParams(MATCH, WRAP))
        start.addView(lineView, LayoutParams(MATCH, WRAP).apply { topMargin = textGap })
        start.layoutParams = LayoutParams(0, WRAP, 1f)
        if (indexOfChild(start) < 0) addView(start)
        if (indexOfChild(block) < 0) addView(block)
        block.layoutParams = LayoutParams(WRAP, WRAP).apply { marginStart = gap }
    }

    /** Flow: the icon beside the text line (8 apart), the values below in one wrapping line; padding 12. */
    private fun arrangeFlow() {
        orientation = VERTICAL
        setPaddingRelative(side, side, side, side)
        start.orientation = HORIZONTAL
        start.gravity = Gravity.CENTER_VERTICAL
        iconView?.let { start.addView(it, LayoutParams(iconPx, iconPx)) }
        start.addView(lineView, LayoutParams(0, WRAP, 1f).apply { marginStart = if (iconView == null) 0 else gap })
        start.layoutParams = LayoutParams(MATCH, WRAP)
        block.layoutParams = LayoutParams(MATCH, WRAP).apply { topMargin = textGap }
    }

    private fun valueLine(color: Int): TextView =
        style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, color).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
}

/** The drawn width of [view]'s text on one line, in px. */
private fun textWidth(view: TextView): Int = ceil(view.paint.measureText(view.text.toString())).toInt()

/**
 * The value lines of a tile: one per line, end-aligned (stacked), or one line of items [gapPx] apart that wraps at the
 * width ([flowing], rows by [KitGeometry.flowRows]), mirrored in RTL.
 */
internal class BatteryBlock(
    context: Context,
    private val gapPx: Int,
) : ViewGroup(context) {
    var flowing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private var rows: List<Int> = emptyList()

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        val max = if (unbounded) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        val childWidth =
            if (unbounded) {
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            } else {
                MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST)
            }
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val views = items()
        views.forEach { it.measure(childWidth, free) }
        val widths = views.map { it.measuredWidth }
        rows = if (flowing) KitGeometry.flowRows(widths, gapPx, max) else widths.indices.toList()
        val grouped = views.indices.groupBy { rows[it] }.values
        val width = grouped.maxOfOrNull { row -> row.sumOf { widths[it] } + gapPx * (row.size - 1) } ?: 0
        val height = grouped.sumOf { row -> row.maxOf { views[it].measuredHeight } }
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        val views = items()
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val width = right - left
        var y = 0
        views.indices.groupBy { rows.getOrElse(it) { index -> index } }.values.forEach { row ->
            var x = 0
            row.forEach { index ->
                val view = views[index]
                val fromStart = if (flowing) x else width - view.measuredWidth
                val at = if (rtl) width - fromStart - view.measuredWidth else fromStart
                view.layout(at, y, at + view.measuredWidth, y + view.measuredHeight)
                x += view.measuredWidth + gapPx
            }
            y += row.maxOf { views[it].measuredHeight }
        }
    }

    private fun items(): List<View> = (0 until childCount).map { getChildAt(it) }
}
