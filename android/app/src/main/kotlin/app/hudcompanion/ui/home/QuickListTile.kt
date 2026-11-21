// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitGlyphDrawable
import app.hudcompanion.shell.kit.KitQuickTileKind
import app.hudcompanion.shell.kit.KitQuickTileSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Opacity
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * The one-column form of a small quick tile (`10-phone-screens.md` 7.2): a full-width card (radius 12, hairline) at
 * least 48 dp high with the icon 24 at the start, the full name (it wraps, never ellipsized) and, at the end, a 36 x 20
 * switch (Silent mode) or the chevron (Screen position). A tap toggles the switch or runs the click listener; a
 * disabled
 * tile is drawn at 38 %, has no ripple, ignores taps and is announced as disabled. TalkBack reads one Switch or
 * Button named by [KitQuickTileSpec.name].
 */
internal class QuickListTile(
    context: Context,
    private val style: KitStyle,
    private val spec: KitQuickTileSpec,
    private val icon: KitGlyphDrawable,
) : LinearLayout(context) {
    private val switch = MiniSwitch(context, style)
    var onChange: ((Boolean) -> Unit)? = null

    /** A switch's state; the icon turns solid and the switch moves with it. A button ignores it. */
    var checked: Boolean = false
        set(value) {
            field = value && spec.kind == KitQuickTileKind.SWITCH
            icon.filled = field
            switch.on = field
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val side = style.px(Space.Phone.SM_DP)
        setPadding(side, side, side, side)
        minimumHeight = style.px(Size.TOUCH_MIN_DP)
        isFocusable = true
        isClickable = true
        contentDescription = spec.name
        tooltipText = spec.name
        val glyph = style.px(Size.Phone.ICON_DP)
        val iconView = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        iconView.setImageDrawable(icon)
        icon.setTintList(ColorStateList.valueOf(style.onSurface))
        addView(iconView, LayoutParams(glyph, glyph))
        val name = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface)
        name.text = spec.name
        name.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(name, LayoutParams(0, WRAP, 1f).apply { marginStart = style.px(Space.Phone.SM_DP) })
        addView(trailing(), trailingParams(glyph))
        background = style.ripple(card(), mask = card())
        if (spec.kind == KitQuickTileKind.SWITCH) {
            setOnClickListener {
                checked = !checked
                onChange?.invoke(checked)
            }
        }
        ViewCompat.setAccessibilityDelegate(this, Announce())
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        background = if (enabled) style.ripple(card(), mask = card()) else card()
        alpha = if (enabled) 1f else Opacity.Phone.DISABLED_PERCENT / PERCENT
    }

    private fun trailing(): View =
        if (spec.kind == KitQuickTileKind.SWITCH) {
            switch
        } else {
            ImageView(context).apply {
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageDrawable(KitGlyph.CHEVRON.drawable(style, style.onSurface))
            }
        }

    private fun trailingParams(glyph: Int): LayoutParams =
        if (spec.kind == KitQuickTileKind.SWITCH) {
            LayoutParams(style.px(SWITCH_W_DP), style.px(SWITCH_H_DP))
        } else {
            LayoutParams(glyph, glyph)
        }

    private fun card(): GradientDrawable =
        GradientDrawable().apply {
            setColor(style.surface)
            cornerRadius = style.px(Component.Card.RADIUS_DP).toFloat()
            setStroke(style.px(Stroke.Phone.HAIRLINE_DP), style.outlineVariant)
        }

    private inner class Announce : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            if (spec.kind == KitQuickTileKind.SWITCH) {
                info.className = Switch::class.java.name
                info.isCheckable = true
                info.isChecked = checked
            } else {
                info.className = Button::class.java.name
                val label = spec.clickLabel
                if (label != null && host.isEnabled) {
                    info.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, label))
                }
            }
        }
    }

    private companion object {
        const val SWITCH_W_DP = 36
        const val SWITCH_H_DP = 20
        const val PERCENT = 100f
    }
}

/** The 36 x 20 switch of the list tile: `accent` track, `on_accent` knob when on; `outline` edge and knob when off. */
private class MiniSwitch(
    context: Context,
    private val style: KitStyle,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var on: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val edge = style.px(Stroke.Phone.HAIRLINE_DP).toFloat()
        paint.style = if (on) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = edge
        paint.color = if (on) style.accent else style.outline
        val inset = if (on) 0f else edge / 2
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, h / 2, h / 2, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (on) style.onAccent else style.outline
        val knob = if (on) h * KNOB_ON else h * KNOB_OFF
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val atEnd = on != rtl
        val cx = if (atEnd) w - h / 2 else h / 2
        canvas.drawCircle(cx, h / 2, knob / 2, paint)
    }

    private companion object {
        const val KNOB_ON = 0.7f
        const val KNOB_OFF = 0.5f
    }
}
