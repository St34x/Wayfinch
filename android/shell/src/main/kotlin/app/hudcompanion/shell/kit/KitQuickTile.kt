// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.Switch
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import app.hudcompanion.uitokens.generated.Space

/**
 * What a [KitQuickTile] shows, all texts from the caller's resources: its [kind], the full [name] (TalkBack label and
 * long-press tooltip: "Silent mode", "Screen position"), the visible [label] line for a state (a switch: "Off" / "On";
 * a button: the short "Position" for both), the 24 dp [icon] (tinted with the content colour) and, for a button, the
 * TalkBack [clickLabel] ("open").
 */
public data class KitQuickTileSpec(
    val kind: KitQuickTileKind,
    val name: CharSequence,
    val label: (Boolean) -> CharSequence,
    val icon: Drawable?,
    val clickLabel: CharSequence? = null,
)

/**
 * A small tile of the Home quick row (T1.413, `10-phone-screens.md` section 7.2): a [HomeTile] (operator 2026-11-15:
 * one template for every tile of the Home grid) in its [centered] variant (operator 2026-11-16): the 24 dp icon and
 * one `label` line 4 below it, both centred horizontally between two 8 dp insets, the group centred vertically. The
 * row gives the size (89 x 89 at 412, 76 x 76 at 360), so it has no least height of its own. A
 * [KitQuickTileKind.SWITCH] toggles on a tap
 * (whole tile = the switch) and inverts when on (`accent` fill, `on_accent` content, the state word changes);
 * [onChange] gets the new state after a tap. A [KitQuickTileKind.BUTTON] runs the click listener. TalkBack reads one
 * Switch or Button named by [KitQuickTileSpec.name]; the visible line is merged into it, not read twice.
 */
public class KitQuickTile(
    context: Context,
    style: KitStyle,
    private val spec: KitQuickTileSpec,
) : HomeTile(context, style, ImageView(context), false) {
    private val image: ImageView = iconView as ImageView

    public var onChange: ((Boolean) -> Unit)? = null

    /** A switch's state; setting it redraws the tile and rewrites the line. A button ignores it. */
    public var checked: Boolean = false
        set(value) {
            field = value && spec.kind == KitQuickTileKind.SWITCH
            refresh()
        }

    init {
        clipToOutline = true
        contentDescription = spec.name
        tooltipText = spec.name
        image.setImageDrawable(spec.icon)
        image.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        lineView.maxLines = 1
        if (spec.kind == KitQuickTileKind.SWITCH) {
            setOnClickListener {
                checked = !checked
                onChange?.invoke(checked)
            }
        }
        ViewCompat.setAccessibilityDelegate(this, TileAccessibility())
        refresh()
    }

    override fun leastHeightPx(widthPx: Int): Int = 0

    override val endInsetDp: Int
        get() = Space.Phone.S_DP

    /** The square quick-control tiles centre the icon and the label (operator 2026-11-16); both insets are 8. */
    override val centered: Boolean
        get() = true

    /** A disabled tile shows its content at 38 %, has no ripple, ignores taps and is announced as disabled. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        refresh()
    }

    private fun refresh() {
        val look = quickTileLook(spec.kind, checked, style.night)
        setCard(look.fill, look.edge, ripple = isEnabled)
        image.imageTintList = ColorStateList.valueOf(look.content)
        lineView.setTextColor(look.content)
        lineView.text = spec.label(checked)
        val content = if (isEnabled) 1f else disabledAlpha()
        image.alpha = content
        lineView.alpha = content
    }

    private inner class TileAccessibility : AccessibilityDelegateCompat() {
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
}
