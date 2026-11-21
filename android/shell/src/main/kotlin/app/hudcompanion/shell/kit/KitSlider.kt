// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.SeekBar
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

/**
 * The texts of a [KitSlider], all from the caller's resources: the TalkBack [name] ("Brightness"), the visible [value]
 * ("30 %"), the spoken [state] ("30 percent"), [auto] ("Auto") and the announcement [autoOff] ("Auto brightness off").
 * No double-tap action (operator 2026-11-15: a tap does nothing; Auto brightness is a Settings row).
 */
public data class KitSliderTexts(
    val name: CharSequence,
    val value: (Int) -> CharSequence,
    val state: (Int) -> CharSequence,
    val auto: CharSequence,
    val autoOff: CharSequence,
)

/**
 * The inline Brightness slider of the Home quick row (T1.413 round 6, `10-phone-screens.md` section 7.2): the whole
 * tile is the `surface_well` track (radius 12, 1 dp `outline_variant`, 2 dp `outline` while dragging); the
 * `slider_fill` level fill grows from the start edge (the right in RTL), fw = 48 + (cw - 48) x (level - 1) / 99; the
 * icon (the pixel sun, 24) sits 12 from the start, the value text 12 from the end. A horizontal drag past the slop
 * with |dx| > |dy| moves the level relative to the touch-down point; a vertical one is left to the page scroll; a tap
 * never changes the level (the Home tile has no click listener, so a tap does nothing; operator 2026-11-15). [onMove]
 * gets every level change (the mirror gain),
 * [onSend] at most one per 300 ms plus the final value; a drag turns [auto] off and calls [onAutoOff]. TalkBack: one
 * Slider, range 1..100, swipe up / down = +/- 5 %.
 */
public class KitSlider(
    context: Context,
    style: KitStyle,
    private val texts: KitSliderTexts,
    icon: Drawable?,
) : View(context) {
    private val painter = SliderPainter(style, icon)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var gesture: KitSliderGesture? = null
    private val rtl: Boolean get() = layoutDirection == LAYOUT_DIRECTION_RTL
    private val dragging: Boolean get() = gesture?.phase == SliderPhase.DRAG

    public var onMove: ((Int) -> Unit)? = null
    public var onSend: ((Int) -> Unit)? = null
    public var onAutoOff: (() -> Unit)? = null

    /** The level 1..100 (clamped); setting it redraws, it does not call [onMove] or [onSend]. */
    public var level: Int = KitSliderMath.MIN
        set(value) {
            field = KitSliderMath.clamp(value)
            refresh()
        }

    /**
     * Auto brightness: at rest the value reads [KitSliderTexts.auto]; while a finger drags the tile it reads the
     * percent of [level] whatever this flag says ([sliderLabel]); the fill shows [level] (the reported one).
     */
    public var auto: Boolean = false
        set(value) {
            field = value
            refresh()
        }

    init {
        isFocusable = true
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        ViewCompat.setAccessibilityDelegate(this, SliderAccessibility())
        refresh()
    }

    /** A disabled slider is drawn at 38 %, takes no drag and no tap, and is announced as disabled. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) finish(cancelled = true)
        alpha = if (enabled) 1f else disabledAlpha()
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    @Suppress("ClickableViewAccessibility") // performClick runs on the tap branch of finish()
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> startGesture(event)
            MotionEvent.ACTION_MOVE -> onMoveEvent(event)
            MotionEvent.ACTION_UP -> finish(cancelled = false)
            MotionEvent.ACTION_CANCEL -> finish(cancelled = true)
            else -> Unit
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val (value, _) = sliderLabel(texts, level, auto, dragging)
        painter.draw(canvas, SliderFrame(width, height, level, rtl, dragging), value)
    }

    private fun startGesture(event: MotionEvent) {
        val track = SliderTrack(width.toFloat(), painter.minFill(), slop, rtl)
        gesture = KitSliderGesture(track, level, event.x, event.y)
    }

    private fun onMoveEvent(event: MotionEvent) {
        val g = gesture ?: return
        val wasDragging = g.phase == SliderPhase.DRAG
        val before = g.level
        val step = g.move(event.x, event.y, event.eventTime)
        if (step.phase == SliderPhase.SCROLL) gesture = null // the page scrolls; the level stays
        if (step.phase != SliderPhase.DRAG) return
        if (!wasDragging) startDrag()
        if (step.changed) apply(before, step.level)
        if (step.send) onSend?.invoke(step.level)
    }

    private fun startDrag() {
        parent?.requestDisallowInterceptTouchEvent(true)
        if (auto) {
            auto = false
            onAutoOff?.invoke()
            announceForAccessibility(texts.autoOff)
        }
        refresh()
    }

    /** Ends the gesture: a tap clicks, a drag sends its final level (also when the drag was cancelled). */
    private fun finish(cancelled: Boolean) {
        val end = gesture?.up() ?: SliderEnd.None
        gesture = null
        when (end) {
            SliderEnd.Tap -> if (!cancelled) performClick()
            is SliderEnd.Drag -> onSend?.invoke(end.level)
            SliderEnd.None -> Unit
        }
        refresh()
    }

    /** Sets the level from a drag or a TalkBack step: redraw, haptic, [onMove]. */
    private fun apply(
        old: Int,
        new: Int,
    ) {
        level = new
        when (KitSliderMath.tick(old, new)) {
            SliderTick.TEN -> performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
            SliderTick.EDGE -> performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
            SliderTick.NONE -> Unit
        }
        onMove?.invoke(new)
    }

    private fun refresh() {
        ViewCompat.setStateDescription(this, sliderLabel(texts, level, auto, dragging).second)
        invalidate()
    }

    private inner class SliderAccessibility : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            // a tap does nothing (operator 2026-11-15), so TalkBack offers no click action for the clickable view
            info.removeAction(AccessibilityActionCompat.ACTION_CLICK)
            info.isClickable = false
            info.className = SeekBar::class.java.name
            info.contentDescription = texts.name
            val min = KitSliderMath.MIN.toFloat()
            val max = KitSliderMath.MAX.toFloat()
            info.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_INT, min, max, level.toFloat())
            if (!host.isEnabled) return
            if (level < KitSliderMath.MAX) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
            if (level > KitSliderMath.MIN) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS)
        }

        override fun performAccessibilityAction(
            host: View,
            action: Int,
            args: Bundle?,
        ): Boolean =
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> change(KitSliderMath.step(level, 1))
                AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> change(KitSliderMath.step(level, -1))
                android.R.id.accessibilityActionSetProgress -> args != null && change(progress(args))
                else -> super.performAccessibilityAction(host, action, args)
            }

        private fun progress(args: Bundle): Int =
            args.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE).toInt()

        /** A TalkBack change is a final value, so the glasses get it at once; it turns Auto off like a drag. */
        private fun change(wanted: Int): Boolean {
            val next = KitSliderMath.clamp(wanted)
            if (!isEnabled || next == level) return false
            if (auto) startDrag()
            apply(level, next)
            onSend?.invoke(next)
            return true
        }
    }
}

/** What one frame of the slider draws: the size in pixels, the level, the direction, whether a drag is on. */
internal data class SliderFrame(
    val width: Int,
    val height: Int,
    val level: Int,
    val rtl: Boolean,
    val dragging: Boolean,
)

/** Draws a [KitSlider]: track, level fill, edge, icon and value text (section 7.2 geometry). */
internal class SliderPainter(
    private val style: KitStyle,
    private val icon: Drawable?,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radius = style.px(Component.Card.RADIUS_DP).toFloat()

    init {
        // set outside an apply block: inside one, `style` would be Paint.style
        textPaint.textSize = style.spPx(Type.Phone.TITLE_SP).toFloat()
        textPaint.color = style.onSurface
    }

    fun minFill(): Float = style.px(KitSliderMath.FILL_MIN_DP).toFloat()

    fun draw(
        canvas: Canvas,
        frame: SliderFrame,
        value: CharSequence,
    ) {
        val w = frame.width.toFloat()
        val h = frame.height.toFloat()
        paint.style = Paint.Style.FILL
        paint.color = SliderColours.track(style.night)
        canvas.drawRoundRect(RectF(0f, 0f, w, h), radius, radius, paint)
        val fw = KitSliderMath.fillWidth(w, minFill(), frame.level)
        paint.color = SliderColours.fill(style.night)
        canvas.drawRoundRect(if (frame.rtl) RectF(w - fw, 0f, w, h) else RectF(0f, 0f, fw, h), radius, radius, paint)
        val edge = style.px(if (frame.dragging) Stroke.Phone.MEDIUM_DP else Stroke.Phone.HAIRLINE_DP).toFloat()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = edge
        paint.color = if (frame.dragging) style.outline else style.outlineVariant
        canvas.drawRoundRect(RectF(edge / 2, edge / 2, w - edge / 2, h - edge / 2), radius, radius, paint)
        drawContent(canvas, frame, value.toString())
    }

    private fun drawContent(
        canvas: Canvas,
        frame: SliderFrame,
        text: String,
    ) {
        val inset = style.px(Space.Phone.SM_DP)
        val size = style.px(KitGeometry.ICON_DP)
        val top = (frame.height - size) / 2
        icon?.let {
            val left = if (frame.rtl) frame.width - inset - size else inset
            it.setBounds(left, top, left + size, top + size)
            it.draw(canvas)
        }
        val x = if (frame.rtl) inset.toFloat() else frame.width - inset - textPaint.measureText(text)
        val baseline = frame.height / 2f - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, x, baseline, textPaint)
    }
}
