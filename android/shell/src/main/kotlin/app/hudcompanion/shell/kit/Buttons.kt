// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import app.hudcompanion.uitokens.generated.FontScale
import app.hudcompanion.uitokens.generated.Opacity
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type
import kotlin.math.roundToInt

/** The four button recipes of `10-phone-screens.md` section 2 (design system 4.1). */
public enum class KitButtonStyle {
    /** `accent` fill, `on_accent` label: the one primary action of a screen. */
    FILLED,

    /** 1 dp `outline`, `on_surface` label. */
    OUTLINED,

    /** No shape, `on_surface` label. */
    TEXT,

    /** No shape, `critical` label; the label names the action, colour is never the only cue. */
    DESTRUCTIVE,
}

/**
 * What a button says and how it looks. [inContainer] picks the nested radius (8) for a button inside a card or dialog,
 * else the control radius (12) of a button standing on the screen. [onSafeSurface] is set for a button that sits on a
 * safe surface (design system 10.3): whatever its [style], it is drawn from the reserved safe palette, an outlined
 * button with an `on_surface` label, identical in every theme.
 */
public data class KitButtonSpec(
    val label: CharSequence,
    val style: KitButtonStyle = KitButtonStyle.FILLED,
    val enabled: Boolean = true,
    val inContainer: Boolean = false,
    val onSafeSurface: Boolean = false,
)

/** A button and what it does. */
public class KitAction(
    public val spec: KitButtonSpec,
    public val onClick: () -> Unit,
)

/** Two actions of one container: the [secondary] (left, or below when stacked) and the [primary]. */
public data class KitActionPair(
    val secondary: KitAction,
    val primary: KitAction,
)

/** The colours of one button; a null [fill] or [outline] is not drawn; [pressedFill] replaces [fill] when pressed. */
internal data class ButtonLook(
    val fill: Int?,
    val pressedFill: Int,
    val content: Int,
    val outline: Int?,
)

internal fun buttonLook(
    style: KitButtonStyle,
    night: Boolean,
    onSafeSurface: Boolean = false,
): ButtonLook {
    fun of(role: Role): Int = KitColours.of(role, night)
    if (onSafeSurface) {
        // no theme colour on a safe surface: no fill and no pressed change, the label and the edge are reserved
        return ButtonLook(null, SafeColours.surface(night), SafeColours.onSurface(night), SafeColours.outline(night))
    }
    return when (style) {
        KitButtonStyle.FILLED -> ButtonLook(of(Role.ACCENT), of(Role.ACCENT), of(Role.ON_ACCENT), null)
        KitButtonStyle.OUTLINED -> ButtonLook(null, of(Role.SURFACE_VARIANT), of(Role.ON_SURFACE), of(Role.OUTLINE))
        KitButtonStyle.TEXT -> ButtonLook(null, of(Role.SURFACE_VARIANT), of(Role.ON_SURFACE), null)
        KitButtonStyle.DESTRUCTIVE -> ButtonLook(null, of(Role.SURFACE_VARIANT), of(Role.CRITICAL), null)
    }
}

/** True when two buttons stand one above the other: from font scale 1.5 on (the labels would not fit side by side). */
internal fun stacksAt(fontScale: Float): Boolean = (fontScale * PERCENT).roundToInt() >= FontScale.Phone.STACK_PERCENT

/** The opacity of a disabled control's content, 0..1 (38 %). */
internal fun disabledAlpha(): Float = Opacity.Phone.DISABLED_PERCENT / PERCENT

private const val PERCENT = 100f
internal const val MEDIUM_WEIGHT = 500

/**
 * One button: at least 48 dp high (the label grows it), radius 12 on the screen or 8 in a container, label 14/20
 * medium. Pressed = `surface_variant` fill (the filled one keeps its fill) plus a ripple clipped to the shape;
 * keyboard focus = a 2 dp `accent` ring; disabled = 38 % opacity and no ripple, still announced as a disabled button
 * (it is a platform [Button], so TalkBack says "button" and "disabled").
 */
public class KitButton(
    context: Context,
    private val style: KitStyle,
    action: KitAction,
) : Button(context, null, 0) {
    private val look = buttonLook(action.spec.style, style.night, action.spec.onSafeSurface)
    private val radius =
        style.px(if (action.spec.inContainer) KitGeometry.BUTTON_RADIUS_NESTED_DP else KitGeometry.BUTTON_RADIUS_DP)

    init {
        style.format(this, Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, look.content)
        typeface = Typeface.create(Typeface.DEFAULT, MEDIUM_WEIGHT, false)
        text = action.spec.label
        gravity = Gravity.CENTER
        isAllCaps = false
        minHeight = style.px(KitGeometry.BUTTON_DP)
        val side = style.px(KitGeometry.BUTTON_PADDING_X_DP)
        val above = style.px(KitGeometry.BUTTON_GAP_DP)
        setPadding(side, above, side, above)
        isEnabled = action.spec.enabled
        setOnClickListener { if (action.spec.enabled) action.onClick() }
        if (action.spec.enabled && action.spec.onSafeSurface) {
            background = states() // a safe surface has no ripple (its press colour would be a theme colour)
            foreground = style.focusRing(radius.toFloat(), look.content)
        } else if (action.spec.enabled) {
            background = style.ripple(rest = states(), mask = shape(style.surface, null))
            foreground = style.focusRing(radius.toFloat()) // above the pressed fill and the ripple: a solid ring
        } else {
            background = states() // a disabled button has no ripple
            alpha = disabledAlpha()
        }
    }

    private fun states(): Drawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(look.pressedFill, look.outline))
            addState(intArrayOf(), shape(look.fill, look.outline))
        }

    private fun shape(
        fill: Int?,
        edge: Int?,
    ): Drawable =
        GradientDrawable().apply {
            fill?.let { setColor(it) }
            cornerRadius = radius.toFloat()
            edge?.let { setStroke(style.px(Stroke.Phone.HAIRLINE_DP), it) }
        }
}

/**
 * Two buttons, [secondary] and [primary], 8 dp apart: side by side with equal widths ((380 - 8) / 2 = 186 at 412),
 * or the primary above the secondary at a font scale of 1.5 and more. The layout is chosen when the view is built.
 */
public class KitButtonPair(
    context: Context,
    style: KitStyle,
    secondary: KitAction,
    primary: KitAction,
) : LinearLayout(context) {
    public val secondaryButton: KitButton = KitButton(context, style, secondary)
    public val primaryButton: KitButton = KitButton(context, style, primary)

    init {
        val gap = style.px(KitGeometry.BUTTON_GAP_DP)
        if (stacksAt(context.resources.configuration.fontScale)) {
            orientation = VERTICAL
            addView(primaryButton, LayoutParams(MATCH, WRAP))
            addView(secondaryButton, LayoutParams(MATCH, WRAP).apply { topMargin = gap })
        } else {
            orientation = HORIZONTAL
            addView(secondaryButton, LayoutParams(0, WRAP, 1f))
            addView(primaryButton, LayoutParams(0, WRAP, 1f).apply { marginStart = gap })
        }
    }
}
