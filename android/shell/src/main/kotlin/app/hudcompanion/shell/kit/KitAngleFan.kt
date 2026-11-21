// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import kotlin.math.ceil

/**
 * The texts of a [KitAngleFan], all from the caller's resources: the TalkBack [name] (`Head-up angle`), the visible
 * [value] of an angle (`15°`, also the label of every tick), the spoken [state] (`15 degrees`) and the name of the
 * [zone] over its call-out (`HeadUp display`).
 */
public data class KitAngleFanTexts(
    val name: CharSequence,
    val value: (Int) -> CharSequence,
    val state: (Int) -> CharSequence,
    val zone: CharSequence,
)

/**
 * What a [KitAngleFan] shows and how it steps: whole degrees from [min] to [max], a tick and a label every
 * [labelStep] degrees, a TalkBack swipe moving [a11yStep] degrees. Nothing of it is fixed in the kit (the glasses
 * take 0 to 60, a screen passes 0, 60, 10, 5).
 */
public data class KitAngleFanSpec(
    val min: Int,
    val max: Int,
    val labelStep: Int,
    val a11yStep: Int,
    val texts: KitAngleFanTexts,
) {
    init {
        require(min < max) { "the range $min..$max is empty" }
        require(labelStep > 0 && a11yStep > 0) { "a step is at least 1 degree" }
    }
}

/**
 * The head-up angle control (design settings-subpages section 4, R18, E2): a side view of a head, a fan of [min] to
 * [max] degrees in front of it with a tick and a label every [KitAngleFanSpec.labelStep] degrees, the zone above the
 * chosen angle filled, a handle on the arc, and the angle in words beside it. The box takes the width it is given and
 * is as high as the fan needs ([FanGeometry]; a larger font shrinks the radius, never the label).
 *
 * A drag starts only on the handle's 48 dp target (it then claims the gesture from the page's scroll); a touch
 * anywhere else scrolls the page and never moves the handle. The angle is the touch's angle around the pivot, clamped
 * and rounded to a whole degree. [onMove] gets every change (a live mirror), [onSend] at most one per 300 ms while
 * dragging plus the final angle (the Brightness slider's rule). Haptics: a tick at each drawn tick, a stronger one at
 * both ends. TalkBack: one `SeekBar` named [KitAngleFanTexts.name] with the integer range and the state in words;
 * swipe up and down move [KitAngleFanSpec.a11yStep] degrees, a set-progress action any whole degree, and the change
 * is sent at once. A disabled fan is drawn at 38 %, takes no drag and is announced disabled. Not mirrored in a
 * right-to-left layout: it is a physical side view.
 */
public class KitAngleFan(
    context: Context,
    style: KitStyle,
    private val spec: KitAngleFanSpec,
) : View(context) {
    private val painter = FanPainter(style, spec)
    private val ends = spec.min..spec.max
    private val density = context.resources.displayMetrics.density
    private var geometry: FanGeometry? = null
    private var drag: KitFanDrag? = null

    public var onMove: ((Int) -> Unit)? = null
    public var onSend: ((Int) -> Unit)? = null

    /** The angle in whole degrees (clamped to the range); setting it redraws, it does not call [onMove] or [onSend]. */
    public var angle: Int = spec.min
        set(value) {
            field = value.coerceIn(ends)
            refresh()
        }

    init {
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        ViewCompat.setAccessibilityDelegate(this, FanAccessibility())
        refresh()
    }

    /** A disabled fan is drawn at 38 %, takes no drag and is announced as disabled. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) finish()
        alpha = if (enabled) 1f else disabledAlpha()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val box = FanBox(width.toFloat(), density, painter.titleLinePx, painter.valueHalfWidth(ends))
        val fan = FanGeometry(ends, box)
        geometry = fan
        setMeasuredDimension(width, ceil(fan.heightPx).toInt())
    }

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: Rect?,
    ) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val fan = geometry ?: return
        painter.draw(canvas, fan, FanFrame(angle, drag != null, isFocused))
    }

    @Suppress("ClickableViewAccessibility") // the fan has no tap action: performClick is not wanted
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val fan = geometry
        if (!isEnabled || fan == null) return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> startDrag(fan, event)
            MotionEvent.ACTION_MOVE -> onDragEvent(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finish()
            else -> drag != null
        }
    }

    /** A touch-down on the handle's target starts a drag and takes the gesture from the page; elsewhere: ignored. */
    private fun startDrag(
        fan: FanGeometry,
        event: MotionEvent,
    ): Boolean {
        if (!fan.hitsHandle(angle, event.x, event.y)) return false
        drag = KitFanDrag(fan, angle)
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate()
        return true
    }

    private fun onDragEvent(event: MotionEvent): Boolean {
        val moving = drag ?: return false
        val before = angle
        val step = moving.move(event.x, event.y, event.eventTime)
        if (step.changed) apply(before, step.angle)
        if (step.send) onSend?.invoke(step.angle)
        return true
    }

    /** Ends the drag (a release or a cancel) and sends the final angle when the glasses do not have it yet. */
    private fun finish(): Boolean {
        val final = drag?.up()
        drag = null
        final?.let { onSend?.invoke(it) }
        invalidate()
        return false
    }

    /** Sets the angle from a drag or a TalkBack step: redraw, haptic, [onMove]. */
    private fun apply(
        old: Int,
        new: Int,
    ) {
        angle = new
        when (fanTick(old, new, ends, spec.labelStep)) {
            SliderTick.TEN -> performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
            SliderTick.EDGE -> performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
            SliderTick.NONE -> Unit
        }
        onMove?.invoke(new)
    }

    private fun refresh() {
        ViewCompat.setStateDescription(this, spec.texts.state(angle))
        invalidate()
    }

    private inner class FanAccessibility : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = SeekBar::class.java.name
            info.contentDescription = spec.texts.name
            val range = spec.min.toFloat()..spec.max.toFloat()
            info.rangeInfo =
                RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_INT, range.start, range.endInclusive, angle.toFloat())
            if (!host.isEnabled) return
            if (angle < spec.max) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            if (angle > spec.min) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
        }

        override fun performAccessibilityAction(
            host: View,
            action: Int,
            args: Bundle?,
        ): Boolean =
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> change(fanStep(angle, 1, spec.a11yStep, ends))
                AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> change(fanStep(angle, -1, spec.a11yStep, ends))
                android.R.id.accessibilityActionSetProgress -> args != null && change(progress(args))
                else -> super.performAccessibilityAction(host, action, args)
            }

        private fun progress(args: Bundle): Int =
            args.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE).toInt()

        /** A TalkBack change is a final value, so the glasses get it at once. */
        private fun change(wanted: Int): Boolean {
            val next = wanted.coerceIn(ends)
            if (!isEnabled || next == angle) return false
            apply(angle, next)
            onSend?.invoke(next)
            return true
        }
    }
}
