// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.TextView
import app.hudcompanion.uitokens.generated.Stroke
import kotlin.math.roundToInt

internal const val MATCH: Int = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP: Int = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * The colours and unit conversions of the component kit. The palette is the light or the dark set of the phone colour
 * tokens (`Color.Phone` / `Color.PhoneDark`), chosen by the night flag of the context's configuration; the kit draws
 * cards and bars from these constants, never from a literal (`themes.xml` carries only window, text and accent).
 */
public class KitStyle(
    private val context: Context,
) {
    /** True in the dark theme (the configuration's night flag); the palette below follows it. */
    public val night: Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val density = context.resources.displayMetrics.density

    public val background: Int = colour(Role.BACKGROUND)
    public val surface: Int = colour(Role.SURFACE)
    public val surfaceVariant: Int = colour(Role.SURFACE_VARIANT)
    public val surfaceWell: Int = colour(Role.SURFACE_WELL)
    public val onSurface: Int = colour(Role.ON_SURFACE)
    public val muted: Int = colour(Role.MUTED)
    public val outline: Int = colour(Role.OUTLINE)
    public val outlineVariant: Int = colour(Role.OUTLINE_VARIANT)
    public val critical: Int = colour(Role.CRITICAL)
    public val accent: Int = colour(Role.ACCENT)
    public val onAccent: Int = colour(Role.ON_ACCENT)
    public val iconTint: Int = colour(Role.ICON_TINT)

    /** The tint of the chat composer's icons (mic idle, attach, expand, Send): `iconTint` muted (I-118). */
    public val composerIcon: Int = colour(Role.COMPOSER_ICON)

    /** The chat composer's outline at rest (I-118): the colour of its 1 dp edge, calmer than `outline`. */
    public val composerOutline: Int = colour(Role.COMPOSER_OUTLINE)

    internal fun colour(role: Role): Int = KitColours.of(role, night)

    /** [dp] in pixels at this screen's density. */
    public fun px(dp: Int): Int = (dp * density).roundToInt()

    /** [sp] in pixels at this screen's density and font scale. */
    public fun spPx(sp: Int): Int =
        TypedValue
            .applyDimension(TypedValue.COMPLEX_UNIT_SP, sp.toFloat(), context.resources.displayMetrics)
            .roundToInt()

    /** A text view of [sp] / [lineSp] (font scale applies to both) in [color]. */
    public fun text(
        sp: Int,
        lineSp: Int,
        color: Int,
    ): TextView = format(TextView(context), sp, lineSp, color)

    /** Sets [view] to [sp] / [lineSp] in [color]; the line height is the whole height of a line. */
    public fun <T : TextView> format(
        view: T,
        sp: Int,
        lineSp: Int,
        color: Int,
    ): T =
        view.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp.toFloat())
            setLineHeight(TypedValue.COMPLEX_UNIT_SP, lineSp.toFloat())
            // a single line gets no spacing added below it, so the line height is also the minimum height
            minHeight = spPx(lineSp)
            includeFontPadding = false
            setTextColor(color)
        }

    /**
     * The press feedback of a row or button: a `surface_variant` ripple clipped to [mask] (any opaque drawable of the
     * view's shape; it is never painted) over [rest], the drawable the view shows at rest (null = nothing, so the
     * view shows what is behind it). The ripple itself paints only while pressed or focused.
     */
    public fun ripple(
        rest: Drawable? = null,
        mask: Drawable = ColorDrawable(surface),
    ): Drawable = RippleDrawable(ColorStateList.valueOf(surfaceVariant), rest, mask)

    /**
     * The keyboard focus ring of a button or row (design system 2.5): a 2 dp `accent` edge of [radiusPx] while the
     * view has focus, nothing otherwise. Set it as the view's foreground, above the ripple, so the ring stays solid.
     * [colour] is the `accent` unless the view sits on a safe surface, which names its own.
     */
    public fun focusRing(
        radiusPx: Float,
        colour: Int = accent,
    ): Drawable =
        StateListDrawable().apply {
            val ring =
                GradientDrawable().apply {
                    cornerRadius = radiusPx
                    setStroke(px(Stroke.Phone.MEDIUM_DP), colour)
                }
            addState(intArrayOf(android.R.attr.state_focused), ring)
            addState(intArrayOf(), GradientDrawable())
        }
}
