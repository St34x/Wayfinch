// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hudcompanion.uitokens.generated.Stroke

/**
 * The bottom action area of a full-screen step (R27, R32): `surface`, 16 dp padding all round, full-width buttons
 * stacked 8 dp apart with the [primary] on top, so it is 80 dp high with one button and 136 dp with two. An
 * `outline_variant` line shows on top once content scrolls under it ([scrolledUnder]). [PageFrame.setActionArea] fixes
 * it above the navigation inset, so the primary action is always visible.
 */
public class KitActionArea(
    context: Context,
    private val style: KitStyle,
    primary: KitAction,
    secondary: KitAction? = null,
) : FrameLayout(context) {
    public val primaryButton: KitButton = KitButton(context, style, primary)
    public val secondaryButton: KitButton? = secondary?.let { KitButton(context, style, it) }
    private val line = View(context).apply { setBackgroundColor(style.outlineVariant) }

    /** Whether content has scrolled under the area; then the top line shows. */
    public var scrolledUnder: Boolean = false
        set(value) {
            field = value
            line.visibility = if (value) VISIBLE else INVISIBLE
        }

    init {
        setBackgroundColor(style.surface)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val pad = style.px(KitGeometry.ACTION_AREA_PADDING_DP)
        column.setPadding(pad, pad, pad, pad)
        column.addView(primaryButton, LinearLayout.LayoutParams(MATCH, WRAP))
        secondaryButton?.let {
            val below = LinearLayout.LayoutParams(MATCH, WRAP)
            below.topMargin = style.px(KitGeometry.BUTTON_GAP_DP)
            column.addView(it, below)
        }
        addView(column, LayoutParams(MATCH, WRAP))
        addView(line, LayoutParams(MATCH, style.px(Stroke.Phone.HAIRLINE_DP), Gravity.TOP))
        scrolledUnder = false
    }
}
