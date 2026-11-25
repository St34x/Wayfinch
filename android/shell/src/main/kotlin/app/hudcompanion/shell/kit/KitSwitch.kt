// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.RadioButton
import android.widget.Switch
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.hudcompanion.uitokens.generated.Stroke

/**
 * The kit's one switch, 52 x 32 dp (the `component.switch` tokens; one size, no tile size). On: `accent` track, 24 dp
 * `on_accent` thumb with a check at the end of the track (the left in right-to-left); off: `surface_variant` track with
 * a 2 dp `outline` edge and a 16 dp `outline` thumb at the start. The check is a shape cue, so the state is not colour
 * alone.
 *
 * It only draws and announces the state: it is no target of its own. The host owns the tap and is at least 48 dp high
 * (a switch row is 56 or 72 dp, the whole row), so the touch target is the host. A host that speaks for the switch
 * itself (the row) sets `importantForAccessibility` to no; a lone one is read by TalkBack as a switch, on or off.
 */
public class KitSwitch(
    context: Context,
    private val style: KitStyle,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Whether the switch is on; setting it redraws the track. */
    public var on: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /**
     * Whether the switch is locked: it keeps its state and cannot be moved, so only the switch is drawn at the disabled
     * opacity (38 %), with its check or its edge; a row around it stays in full colour. Announced as disabled.
     */
    public var locked: Boolean = false
        set(value) {
            field = value
            alpha = switchAlpha(value)
        }

    init {
        ViewCompat.setAccessibilityDelegate(
            this,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.announceAsSwitch(on, locked)
                }
            },
        )
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        setMeasuredDimension(style.px(KitGeometry.SWITCH_TRACK_W_DP), style.px(KitGeometry.SWITCH_TRACK_H_DP))
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val edge = style.px(Stroke.Phone.MEDIUM_DP).toFloat()
        paint.style = Paint.Style.FILL
        paint.color = if (on) style.accent else style.surfaceVariant
        canvas.drawRoundRect(RectF(0f, 0f, w, h), h / 2, h / 2, paint)
        if (!on) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = edge
            paint.color = style.outline
            canvas.drawRoundRect(RectF(edge / 2, edge / 2, w - edge / 2, h - edge / 2), h / 2, h / 2, paint)
        }
        val thumb = style.px(if (on) KitGeometry.SWITCH_THUMB_ON_DP else KitGeometry.SWITCH_THUMB_OFF_DP) / 2f
        val cx = KitGeometry.switchThumbCenterX(w, h, on, layoutDirection == LAYOUT_DIRECTION_RTL)
        paint.style = Paint.Style.FILL
        paint.color = if (on) style.onAccent else style.outline
        canvas.drawCircle(cx, h / 2, thumb, paint)
        if (on) drawCheck(canvas, cx, h / 2, thumb)
    }

    private fun drawCheck(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
    ) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = radius / CHECK_STROKE_DIVISOR
        paint.color = style.accent
        val unit = radius / CHECK_HALF_GRID
        canvas.save()
        canvas.translate(cx, cy)
        canvas.drawLines(CHECK.map { it * unit }.toFloatArray(), paint)
        canvas.restore()
    }

    private companion object {
        val CHECK = floatArrayOf(-4f, 0f, -1f, 3f, -1f, 3f, 4f, -3f)
        const val CHECK_STROKE_DIVISOR = 6f
        const val CHECK_HALF_GRID = 12f
    }
}

/** What TalkBack reads for one choice of a single-choice card: a checkable radio choice, [selected] or not. */
internal fun AccessibilityNodeInfoCompat.announceAsChoice(selected: Boolean) {
    className = RadioButton::class.java.name
    isCheckable = true
    isChecked = selected
}

/** The opacity of a switch: full, or the disabled 38 % while it is [locked] (a locked switch is drawn, not hidden). */
internal fun switchAlpha(locked: Boolean): Float = if (locked) disabledAlpha() else 1f

/**
 * What TalkBack reads for a switch (the row and a lone [KitSwitch] share it): a checkable switch, [on] or off; a
 * [locked] one is also announced as disabled, an unlocked one keeps the disabled state of its own view.
 */
internal fun AccessibilityNodeInfoCompat.announceAsSwitch(
    on: Boolean,
    locked: Boolean = false,
) {
    className = Switch::class.java.name
    isCheckable = true
    isChecked = on
    if (locked) isEnabled = false
}
