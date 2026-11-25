// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Elevation
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val PERCENT = 100

// The three dots and their menu (attachments UX section 5, sheet 4 frames 1-3): the tokens they read.
private const val BOX_DP: Int = Size.Phone.TOUCH_MIN_DP // ui-literal-ok: the three dots' 48 dp box (UX 5)
private const val GLYPH_DP: Int = Size.Phone.ICON_DP // ui-literal-ok: the dots glyph, 24 dp (UX 5)
private const val MENU_RADIUS_DP: Int = Radius.CONTAINER_DP // ui-literal-ok: the menu's radius 12 (UX section 5)
private const val MENU_ELEVATION_DP: Int = Elevation.Phone.RAISED_DP // ui-literal-ok: the menu's 3 dp (UX 5)
private const val MENU_DROP_DP: Int = Space.Phone.XS_DP // ui-literal-ok: 4 dp under the dots box (UX step 13)
private const val MENU_PAD_DP: Int = Space.Phone.S_DP // ui-literal-ok: the menu's vertical padding 8 (UX 5)
private const val MENU_SIDE_DP: Int = Space.Phone.MARGIN_DP // ui-literal-ok: an item's side padding 16 (UX 5)
private const val MENU_MIN_DP: Int = 160 // ui-literal-ok: the menu's least width, UX section 5 (designer's value)
private const val MENU_LINE_DP: Int = Component.Card.OUTLINE_DP // ui-literal-ok: the menu hairline, as the card (UX 5)
private const val MENU_SP: Int = Type.Phone.BODY_SP // ui-literal-ok: the items' body type (UX section 5)
private const val MENU_LINE_SP: Int = Type.Phone.BODY_LINE_SP // ui-literal-ok: the items' body line (UX 5)

/**
 * The three dots of a file card (attachments UX step 12, ATT-UI-50): the `more` glyph (24 dp) in a 48 dp box with the
 * name `More options`, 38 % and not clickable when [dead]; a tap on the live dots calls [onTap] with the box.
 */
internal fun fileDots(
    context: Context,
    style: KitStyle,
    dead: Boolean,
    onTap: (View) -> Unit,
): FrameLayout {
    val box = FrameLayout(context)
    box.contentDescription = context.getString(R.string.app_assistant_file_more)
    box.background = style.ripple()
    box.isFocusable = true
    val glyph = View(context).apply { background = KitGlyph.MORE.drawable(style) }
    glyph.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    box.addView(glyph, FrameLayout.LayoutParams(style.px(GLYPH_DP), style.px(GLYPH_DP), Gravity.CENTER))
    box.isEnabled = !dead
    box.alpha = (if (dead) AssistantGeometry.SEND_DISABLED_PERCENT else PERCENT) / PERCENT.toFloat()
    box.setOnClickListener { if (!dead) onTap(box) }
    return box
}

/**
 * The three-dots menu of a file card (attachments UX step 13, sheet 4 frame 2): the platform popup with the kit's
 * tokens (the kit has no menu component), `surface`, radius 12, a hairline, elevation 3 dp, items 48 dp with `body`
 * text and no divider, under the dots with its right edge on theirs. It closes on a tap outside, on back and on any
 * item. It lists Save, Share and Open in another app, in that order.
 */
internal class AgentFileMenu(
    private val context: Context,
    private val style: KitStyle,
) {
    /** The open popup, or null: for the instrumented tests of its look. */
    var open: PopupWindow? = null
        private set

    /** Opens the menu under [dots]; [onSave], [onShare] and [onOpen] run after it closed. */
    fun show(
        dots: View,
        onSave: () -> Unit,
        onShare: () -> Unit,
        onOpen: () -> Unit,
    ) {
        open?.dismiss()
        val popup = popup(onSave, onShare, onOpen)
        popup.setOnDismissListener { if (open === popup) open = null }
        open = popup
        popup.showAsDropDown(dots, 0, style.px(MENU_DROP_DP), Gravity.END)
    }

    /** The menu's popup, not shown yet: Save, Share and Open in another app, each closing it before its action. */
    fun popup(
        onSave: () -> Unit,
        onShare: () -> Unit,
        onOpen: () -> Unit,
    ): PopupWindow {
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.setPadding(0, style.px(MENU_PAD_DP), 0, style.px(MENU_PAD_DP))
        column.minimumWidth = style.px(MENU_MIN_DP)
        val popup = PopupWindow(column, WRAP, WRAP, true) // focusable: back and a tap outside close it
        val fill = GradientDrawable() // ui-literal-ok: the menu's surface, as the answer card's (UX section 5)
        fill.setColor(style.surface)
        fill.cornerRadius = style.px(MENU_RADIUS_DP).toFloat()
        fill.setStroke(style.px(MENU_LINE_DP), style.outlineVariant)
        popup.setBackgroundDrawable(fill)
        popup.elevation = style.px(MENU_ELEVATION_DP).toFloat()
        popup.isOutsideTouchable = true
        listOf(
            R.string.app_assistant_file_save to onSave,
            R.string.app_assistant_file_share to onShare,
            R.string.app_assistant_file_open to onOpen,
        ).forEach {
            column.addView(item(it.first, popup, it.second), LinearLayout.LayoutParams(MATCH, style.px(BOX_DP)))
        }
        return popup
    }

    private fun item(
        label: Int,
        popup: PopupWindow,
        action: () -> Unit,
    ): TextView =
        style.text(MENU_SP, MENU_LINE_SP, style.onSurface).apply {
            setText(label)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(style.px(MENU_SIDE_DP), 0, style.px(MENU_SIDE_DP), 0)
            background = style.ripple()
            isFocusable = true
            setOnClickListener {
                popup.dismiss()
                action()
            }
        }
}
