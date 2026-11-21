// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Type

/** A banner's content: an [icon] (tinted `critical` when [critical]), a [title] and a [body] line. */
public data class KitBannerSpec(
    val icon: Drawable,
    val title: CharSequence,
    val body: CharSequence,
    val critical: Boolean = false,
)

/** The card shape of a banner: `surface`, radius 12, a hairline `outline_variant` when [edge] is set. */
private fun KitStyle.bannerShape(edge: Boolean): GradientDrawable =
    GradientDrawable().apply {
        setColor(surface)
        cornerRadius = px(KitGeometry.BANNER_RADIUS_DP).toFloat()
        if (edge) setStroke(px(Component.Card.OUTLINE_DP), outlineVariant)
    }

private fun KitStyle.tinted(spec: KitBannerSpec): Drawable =
    spec.icon.mutate().apply { setTint(if (spec.critical) critical else onSurface) }

/**
 * A row banner: a card of at least 72 dp with the icon at x 32, title and body from x 72 up to the chevron, a 24 dp
 * chevron ending at x 380, ripple on press; the whole card is the target (it extends [ListRow]). TalkBack reads the
 * title and the body as one button.
 */
public class KitRowBanner(
    context: Context,
    style: KitStyle,
    spec: KitBannerSpec,
    onClick: () -> Unit,
) : ListRow(
        context,
        style,
        RowContent(spec.title, spec.body, icon = style.tinted(spec), trailing = RowTrailing.Chevron),
    ) {
    init {
        val pad = style.px(KitGeometry.CARD_PADDING_DP)
        setPadding(pad, pad, pad, pad)
        background = style.ripple(rest = style.bannerShape(edge = true), mask = style.bannerShape(edge = false))
        setOnClickListener { onClick() }
        ViewCompat.setAccessibilityDelegate(this, ButtonRole)
    }

    private object ButtonRole : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(
            host: View,
            info: AccessibilityNodeInfoCompat,
        ) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = android.widget.Button::class.java.name
        }
    }
}

/**
 * An action banner: card padding 16, icon + title + body (no chevron), 16 below a button row, end-aligned, buttons 48
 * dp high with radius 8, 8 apart; at least 164 dp high. The card itself is no target. From a font scale of 1.5 the two
 * buttons stand one above the other, right-aligned, the primary on top.
 */
public class KitActionBanner(
    context: Context,
    style: KitStyle,
    spec: KitBannerSpec,
    actions: KitActionPair,
) : LinearLayout(context) {
    public val secondaryButton: KitButton = KitButton(context, style, inCard(actions.secondary))
    public val primaryButton: KitButton = KitButton(context, style, inCard(actions.primary))
    public val header: LinearLayout = LinearLayout(context)

    init {
        orientation = VERTICAL
        val pad = style.px(KitGeometry.CARD_PADDING_DP)
        setPadding(pad, pad, pad, pad)
        minimumHeight = style.px(KitGeometry.ACTION_BANNER_MIN_DP)
        background = style.bannerShape(edge = true)
        buildHeader(context, style, spec)
        addView(header, LayoutParams(MATCH, WRAP))
        addView(buttonRow(context, style), LayoutParams(MATCH, WRAP).apply { topMargin = pad })
    }

    private fun buildHeader(
        context: Context,
        style: KitStyle,
        spec: KitBannerSpec,
    ) {
        val icon = ImageView(context).apply { setImageDrawable(style.tinted(spec)) }
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val size = style.px(KitGeometry.BANNER_ICON_DP)
        val gap = style.px(KitGeometry.BETWEEN_GROUPS_DP)
        header.addView(icon, LayoutParams(size, size).apply { marginEnd = gap })
        val title = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface).apply { text = spec.title }
        val body = style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.muted).apply { text = spec.body }
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        column.addView(title, LayoutParams(MATCH, WRAP))
        column.addView(body, LayoutParams(MATCH, WRAP).apply { topMargin = style.px(KitGeometry.TEXT_GAP_DP) })
        header.addView(column, LayoutParams(0, WRAP, 1f))
        header.isScreenReaderFocusable = true // title and body are read as one item
    }

    private fun buttonRow(
        context: Context,
        style: KitStyle,
    ): LinearLayout {
        val gap = style.px(KitGeometry.BUTTON_GAP_DP)
        val row = LinearLayout(context)
        if (stacksAt(context.resources.configuration.fontScale)) {
            row.orientation = VERTICAL
            row.gravity = Gravity.END
            row.addView(primaryButton, LayoutParams(WRAP, WRAP))
            row.addView(secondaryButton, LayoutParams(WRAP, WRAP).apply { topMargin = gap })
        } else {
            row.gravity = Gravity.END
            row.addView(secondaryButton, LayoutParams(WRAP, WRAP))
            row.addView(primaryButton, LayoutParams(WRAP, WRAP).apply { marginStart = gap })
        }
        return row
    }

    private companion object {
        fun inCard(action: KitAction): KitAction = KitAction(action.spec.copy(inContainer = true), action.onClick)
    }
}
