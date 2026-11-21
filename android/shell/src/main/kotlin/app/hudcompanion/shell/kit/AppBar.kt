// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.shell.R
import app.hudcompanion.uitokens.generated.Elevation
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

/** The one button at the end of an [AppBar]: a pixel [glyph], the [description] a screen reader says, the tap. */
public class AppBarAction(
    public val glyph: KitGlyph,
    public val description: CharSequence,
    public val onClick: () -> Unit,
)

/**
 * The top app bar (PS §2): at least 64 dp high, flat on `background` at rest, `surface` with the raised elevation and
 * an `outline_variant` bottom line once content scrolls under it ([raised]). A top-level screen has its title at x 16;
 * a sub-page ([onBack] set) has a 48 x 48 back button at x 4..52 and its title at x 56. An [action] adds one 48 x 48
 * button at the end, 4 dp from the edge (the back button's inverse, the glyph in `icon_tint`, the kit's ripple and
 * focus ring); the title then ends where the button starts. One line, end ellipsis.
 */
@Suppress("LongParameterList") // reason: the bar's one optional end action beside the back action; both are data
public class AppBar(
    context: Context,
    private val style: KitStyle,
    title: CharSequence,
    onBack: (() -> Unit)? = null,
    action: AppBarAction? = null,
) : FrameLayout(context) {
    public val titleView: TextView = style.text(Type.Phone.TITLE_SP, Type.Phone.TITLE_LINE_SP, style.onSurface)
    public val backButton: View? = onBack?.let { buildBackButton(it) }

    /** The end button of the [AppBarAction], or null. Its `contentDescription` is the action's name. */
    public val actionButton: View? = action?.let { buildActionButton(it) }
    private val line = View(context).apply { setBackgroundColor(style.outlineVariant) }

    /** Raised (scrolled under) or flat; the app bar draws both states itself. */
    public var raised: Boolean = false
        set(value) {
            field = value
            setBackgroundColor(if (value) style.surface else style.background)
            elevation = style.px(if (value) Elevation.Phone.RAISED_DP else Elevation.Phone.FLAT_DP).toFloat()
            line.visibility = if (value) VISIBLE else INVISIBLE
        }

    init {
        minimumHeight = style.px(KitGeometry.APP_BAR_DP)
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val button = style.px(KitGeometry.BACK_BUTTON_DP)
        val inset = style.px(KitGeometry.BACK_INSET_DP)
        backButton?.let { row.addView(it, LinearLayout.LayoutParams(button, button).apply { marginStart = inset }) }
        val start = if (backButton == null) KitGeometry.SCREEN_MARGIN_DP else KitGeometry.BACK_INSET_DP
        titleView.text = title
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.END
        titleView.isAccessibilityHeading = true
        val titleParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        titleParams.marginStart = style.px(start)
        titleParams.marginEnd = style.px(KitGeometry.titleEndDp(actionButton != null))
        row.addView(titleView, titleParams)
        actionButton?.let { row.addView(it, LinearLayout.LayoutParams(button, button).apply { marginEnd = inset }) }
        addView(row, LayoutParams(MATCH, MATCH))
        addView(line, LayoutParams(MATCH, style.px(Stroke.Phone.HAIRLINE_DP), Gravity.BOTTOM))
        raised = false
    }

    private fun buildBackButton(onBack: () -> Unit): View =
        FrameLayout(context).apply {
            contentDescription = context.getString(R.string.kit_back)
            background = style.ripple()
            isClickable = true
            setOnClickListener { onBack() }
            val glyph = GlyphView(context, style, KitGlyph.BACK)
            addView(glyph, LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }

    private fun buildActionButton(action: AppBarAction): View =
        FrameLayout(context).apply {
            contentDescription = action.description
            background = style.ripple()
            foreground = style.focusRing(0f)
            isClickable = true
            setOnClickListener { action.onClick() }
            addView(GlyphView(context, style, action.glyph), LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
}
