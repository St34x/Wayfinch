// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import app.hudcompanion.uitokens.generated.Component

/**
 * A card (PS §2): `surface`, radius 12, a hairline `outline_variant`, 16 dp padding left and right and none above and
 * below (rows are flush with the card edges, so a one-row card is as high as its row), no shadow. [addRow] stacks list
 * rows flush with a 1 dp `outline_variant` divider between them, from the text column (x 72 with an icon, x 32
 * without) to the card's right edge, so a row's target and its ripple span the card's inner width.
 */
public class Card(
    context: Context,
    private val style: KitStyle,
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        clipToPadding = false
        val pad = style.px(KitGeometry.CARD_PADDING_DP)
        setPadding(pad, 0, pad, 0) // rows are flush with the card edges (PS-41, mockups): padding on the sides only
        clipToOutline = true // a row ripple stays inside the rounded corners
        background =
            GradientDrawable().apply {
                setColor(style.surface)
                cornerRadius = style.px(KitGeometry.CARD_RADIUS_DP).toFloat()
                setStroke(style.px(Component.Card.OUTLINE_DP), style.outlineVariant)
            }
    }

    /** Adds [row]; the divider above it starts where the row's text starts. */
    public fun addRow(row: ListRow) {
        if (childCount > 0) {
            val divider = View(context).apply { setBackgroundColor(style.outlineVariant) }
            val params = LayoutParams(MATCH, style.px(Component.Card.OUTLINE_DP))
            params.marginStart = row.textStartPx()
            params.marginEnd = -style.px(KitGeometry.CARD_PADDING_DP)
            addView(divider, params)
        }
        addView(row, LayoutParams(MATCH, WRAP))
    }

    /**
     * Adds [content] that is no row (the angle fan, a block with a button): the card's padding above and below it, and
     * the card's side padding as before, so the card is as high as its content and the padding. Rows are not given
     * this padding (they are flush with the card's edges).
     */
    public fun addContent(content: View) {
        val pad = style.px(KitGeometry.CARD_PADDING_DP)
        addView(content, LayoutParams(MATCH, WRAP).apply { setMargins(0, pad, 0, pad) })
    }
}
