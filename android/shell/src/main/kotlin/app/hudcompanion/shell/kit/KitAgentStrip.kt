// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Scroller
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
private const val MS_PER_SECOND = 1000 // the unit of the fling speed: px per second

/**
 * The open agent chip (the chip loop of 2026-11-22, on the look of mockup v2): a strip in the chip's own 48 dp band, a
 * glass pill across it ([KitGeometry.AGENT_GLASS_DP], 40 dp: the chip height and 4 dp more on each side). The active
 * name stands in the middle on a chip-high (32 dp) `surface_variant` pill in `label`, 4 dp from the glass on every
 * side; its neighbours run left and right in `muted` `caption` at 90 / 80 / 70 % and are cut by the strip's edges;
 * no name is drawn twice. A horizontal drag turns it one name per 48 dp, endless from three names on ([KitAgentDrum]);
 * a fling carries on with the platform's fling physics and decelerate interpolator and stops on a whole name,
 * unless the system removes animations (then the strip stops where the finger stops). A tap on any shown name picks it
 * ([onPick]; the operator's amendment of 2026-11-22, R50: it need not be centred first). Built and placed by
 * [KitAgentChip]; screen readers never meet it (TalkBack opens a plain list instead).
 */
public class KitAgentStrip internal constructor(
    context: Context,
    private val style: KitStyle,
) : FrameLayout(context) {
    /** The index of the name a tap picked. */
    public var onPick: (Int) -> Unit = {}

    /** The index of the highlighted (centred) name. */
    public var centre: Int = 0
        private set

    private val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val config = ViewConfiguration.get(context)
    private val stepPx = style.px(Size.Phone.TOUCH_MIN_DP)
    private var names: List<String> = emptyList()
    private var shown: List<Int> = emptyList()
    private var shownAt = 0
    private var downX = 0f
    private var base = 0
    private var moved = false
    private var touching = false
    private var pending: KitAgentSpec? = null
    private var given: KitAgentSpec? = null
    private var velocity: VelocityTracker? = null
    private var fling: ValueAnimator? = null
    private val highlight =
        GradientDrawable().apply {
            setColor(style.surfaceVariant)
            cornerRadius = style.px(KitGeometry.AGENT_PILL_DP).toFloat()
        }

    init {
        clipToOutline = true // the names are cut by the glass pill, not by the band
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(row)
        visibility = GONE
    }

    /** Shows [names] with [picked] centred, the glass pill centred in a band of [band] px. */
    internal fun show(
        names: List<String>,
        picked: Int,
        band: Int,
    ) {
        val inset = maxOf(0, band - style.px(KitGeometry.AGENT_GLASS_DP)) / 2
        background = InsetDrawable(agentGlass(style), 0, inset, 0, inset)
        given = KitAgentSpec(names, picked)
        rebuild(names, picked)
        visibility = VISIBLE
    }

    /** A new agent list while open: applied at once, or when the finger lifts; the active one stays centred. */
    internal fun update(spec: KitAgentSpec) {
        if (spec == given) return // a redraw with the same agents keeps where he turned the strip
        given = spec
        if (touching) {
            pending = spec
        } else {
            fling?.cancel()
            rebuild(spec.names, spec.picked)
        }
    }

    /** Closes the strip: a running fling and a waiting update end with it. */
    internal fun hide() {
        fling?.cancel()
        pending = null
        touching = false
        visibility = GONE
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val gap = style.px(KitGeometry.AGENT_FILL_GAP_DP)
        val widest = measuredWidth - 2 * gap // a long name keeps its gap at the ends
        (row.getChildAt(shownAt) as? TextView)?.let { if (it.maxWidth != widest) it.maxWidth = widest }
        val pill = MeasureSpec.makeMeasureSpec(style.px(KitGeometry.AGENT_GLASS_DP), MeasureSpec.EXACTLY)
        row.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), pill) // the names are never squeezed
    }

    override fun onLayout(
        changed: Boolean,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        val rowTop = (bottom - top - row.measuredHeight) / 2
        row.layout(0, rowTop, row.measuredWidth, rowTop + row.measuredHeight)
        val highlight = row.getChildAt(shownAt) ?: return
        row.translationX = (right - left) / 2f - (highlight.left + highlight.width / 2f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) velocity = VelocityTracker.obtain()
        velocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fling?.cancel()
                downX = event.x
                base = centre
                moved = false
                touching = true
            }

            MotionEvent.ACTION_MOVE -> {
                moved = moved || abs(event.x - downX) > config.scaledTouchSlop
                if (moved) turn(base, KitAgentDrum.stepsOf(event.x - downX, stepPx))
            }

            MotionEvent.ACTION_UP -> {
                lift(event.x)
                performClick()
            }

            MotionEvent.ACTION_CANCEL -> {
                lift(null)
            }
        }
        return true
    }

    /** The finger is up: a waiting update first, else the fling of a drag, else a tap on a shown name picks it. */
    private fun lift(x: Float?) {
        touching = false
        val update = pending
        pending = null
        when {
            update != null -> rebuild(update.names, update.picked)
            moved -> carry(flung(velocity, config, context))
            x != null -> tapped(row, shown, x)?.let(onPick)
        }
        velocity?.recycle()
        velocity = null
    }

    /** The fling [physics] carries the strip on by whole names, along the decelerate interpolator. */
    private fun carry(physics: Scroller?) {
        val steps = KitAgentDrum.stepsOf(physics?.finalX?.toFloat() ?: 0f, stepPx)
        if (physics == null || steps == 0) return
        val from = centre
        fling =
            ValueAnimator.ofInt(0, steps).apply {
                duration = physics.duration.toLong()
                interpolator = DecelerateInterpolator()
                addUpdateListener { turn(from, it.animatedValue as Int) }
                start()
            }
    }

    private fun turn(
        from: Int,
        steps: Int,
    ) {
        val to = KitAgentDrum.step(from, steps, names.size)
        if (to != centre) rebuild(names, to)
    }

    /** The names of the window around [middle], each once, [middle] on the highlight. */
    private fun rebuild(
        names: List<String>,
        middle: Int,
    ) {
        this.names = names
        centre = middle.coerceIn(0, maxOf(0, names.size - 1))
        row.removeAllViews()
        val window = KitAgentDrum.window(centre, names.size)
        shown = window
        shownAt = maxOf(0, window.indexOf(centre))
        window.forEachIndexed { at, index -> row.addView(stripLabel(style, names[index], at - shownAt, highlight)) }
        requestLayout()
    }
}

/** The platform's fling of the last drag, or null: too slow, or the system removes animations. */
private fun flung(
    tracker: VelocityTracker?,
    config: ViewConfiguration,
    context: Context,
): Scroller? {
    tracker?.computeCurrentVelocity(MS_PER_SECOND, config.scaledMaximumFlingVelocity.toFloat())
    val speed = tracker?.xVelocity ?: 0f
    if (abs(speed) < config.scaledMinimumFlingVelocity || !ValueAnimator.areAnimatorsEnabled()) return null
    return Scroller(context).apply { fling(0, 0, speed.toInt(), 0, Int.MIN_VALUE, Int.MAX_VALUE, 0, 0) }
}

/** The index of the [shown] name under [x] (strip pixels) in [row], or null between or beside the names. */
private fun tapped(
    row: LinearLayout,
    shown: List<Int>,
    x: Float,
): Int? {
    val at = (0 until row.childCount).firstOrNull { under(row.getChildAt(it), row.translationX, x) }
    return at?.let(shown::getOrNull)
}

/** Whether [x] (strip pixels) lies on [view], a name of the row shifted by [shift]. */
private fun under(
    view: View?,
    shift: Float,
    x: Float,
): Boolean = view != null && x >= view.left + shift && x <= view.left + shift + view.width

/** The centred name in `label` on the [highlight], ellipsised; a neighbour in `muted` `caption`, faded by distance. */
private fun stripLabel(
    style: KitStyle,
    name: String,
    distance: Int,
    highlight: GradientDrawable,
): TextView {
    val view =
        if (distance == 0) {
            style.text(KitGeometry.AGENT_NAME_SP, KitGeometry.AGENT_NAME_LINE_SP, style.onSurface).apply {
                ellipsize = TextUtils.TruncateAt.END
                background = highlight
            }
        } else {
            style.text(KitGeometry.AGENT_PEEK_SP, KitGeometry.AGENT_PEEK_LINE_SP, style.muted)
        }
    return view.apply {
        text = name
        maxLines = 1
        gravity = Gravity.CENTER
        val side = style.px(KitGeometry.AGENT_PILL_SIDE_DP)
        setPadding(side, 0, side, 0)
        minHeight = style.px(KitGeometry.AGENT_PILL_DP)
        alpha = KitAgentDrum.alphaPercent(distance).toFloat() / PERCENT
    }
}
