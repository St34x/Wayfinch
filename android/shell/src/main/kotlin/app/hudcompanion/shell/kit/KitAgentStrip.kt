// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import app.hudcompanion.uitokens.generated.Size
import kotlin.math.abs

/** The chip and its strip: `surface` at 68 % (the mockup's glass), a hairline `outline_variant` edge, fully round. */
internal fun agentGlass(style: KitStyle): GradientDrawable =
    GradientDrawable().apply {
        setColor(ColorUtils.setAlphaComponent(style.surface, GLASS_PERCENT * OPAQUE / PERCENT))
        cornerRadius = style.px(KitGeometry.AGENT_PILL_DP).toFloat() // above half the height: fully round
        setStroke(style.px(KitGeometry.AGENT_EDGE_DP), style.outlineVariant)
    }

private const val GLASS_PERCENT = 68
private const val OPAQUE = 255
private const val PERCENT = 100

/**
 * The open agent chip (mockup v2 frames a-d): a strip one touch target high, lying over the message list. The
 * highlighted name stands at the anchor (above the chip's centre, where the finger was) on a `surface_variant` pill;
 * its neighbours run left and right at 90 / 80 / 70 % and are cut by the strip's edges. A horizontal swipe turns it one
 * name per 48 dp; a tap on the highlighted name picks it ([onPick]); a tap on another name does nothing. Built and
 * placed by [KitAgentChip]; screen readers never meet it (TalkBack opens a plain list instead).
 */
public class KitAgentStrip internal constructor(
    context: Context,
    private val style: KitStyle,
) : FrameLayout(context) {
    /** The index of the name a tap on the highlight picked. */
    public var onPick: (Int) -> Unit = {}

    /** The index of the highlighted name. */
    public var centre: Int = 0
        private set

    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var names: List<String> = emptyList()
    private var anchorPx = 0
    private var downX = 0f
    private var base = 0
    private var moved = false
    private val highlight =
        GradientDrawable().apply {
            setColor(style.surfaceVariant)
            cornerRadius = style.px(KitGeometry.AGENT_PILL_DP).toFloat()
        }

    init {
        background = agentGlass(style)
        clipToOutline = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(row)
        visibility = GONE
    }

    /** Shows [names] with [picked] highlighted at [anchor] px from the strip's left edge. */
    internal fun show(
        names: List<String>,
        picked: Int,
        anchor: Int,
    ) {
        this.names = names
        centre = picked
        anchorPx = anchor
        row.removeAllViews()
        names.forEach { row.addView(label(it)) }
        restyle()
        visibility = VISIBLE
        requestLayout()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val height = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        row.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), height) // the names are never squeezed
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        val highlight = row.getChildAt(centre) ?: return
        row.translationX = anchorPx - (highlight.left + highlight.width / 2f)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                base = centre
                moved = false
            }

            MotionEvent.ACTION_MOVE -> {
                moved = moved || abs(event.x - downX) > slop
                if (moved) turn(KitAgentDrum.stepsOf(event.x - downX, style.px(Size.Phone.TOUCH_MIN_DP)))
            }

            MotionEvent.ACTION_UP -> {
                if (!moved && onHighlight(event.x)) onPick(centre)
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun turn(steps: Int) {
        val to = KitAgentDrum.step(base, steps, names.size)
        if (to == centre) return
        centre = to
        restyle()
        requestLayout()
    }

    private fun onHighlight(x: Float): Boolean {
        val highlight = row.getChildAt(centre) ?: return false
        val start = highlight.left + row.translationX
        return x >= start && x <= start + highlight.width
    }

    private fun label(name: String): TextView =
        style.text(KitGeometry.AGENT_NAME_SP, KitGeometry.AGENT_NAME_LINE_SP, style.onSurface).apply {
            text = name
            maxLines = 1
            gravity = Gravity.CENTER
            val side = style.px(KitGeometry.AGENT_PILL_SIDE_DP)
            setPadding(side, 0, side, 0)
            minHeight = style.px(KitGeometry.AGENT_PILL_DP)
        }

    /** The highlight pill on the centre name, the 90 / 80 / 70 % steps on its neighbours, nothing beyond. */
    private fun restyle() {
        for (index in 0 until row.childCount) {
            val name: View = row.getChildAt(index)
            val percent = KitAgentDrum.alphaPercent(index - centre)
            name.alpha = percent.toFloat() / PERCENT
            name.visibility = if (percent == 0) INVISIBLE else VISIBLE
            name.background = if (index == centre) highlight else null
        }
    }
}
