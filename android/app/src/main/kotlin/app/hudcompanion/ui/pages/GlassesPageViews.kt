// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitProgressBar
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/**
 * The views of PS-42 (T1.386a): the status card (name, state word, battery line, a 4 dp bar while connecting), the one
 * primary action, the effect caption, the Forget card and its failure line. [render] rebuilds [content] from a
 * [GlassesPageModel]; the page only shows what the model says and starts nothing by itself. Sizes and colours come
 * from the tokens through [KitStyle].
 */
internal class GlassesPageViews(
    private val context: Context,
    private val style: KitStyle,
) {
    val content: LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun render(
        model: GlassesPageModel,
        onAction: (GlassesAction) -> Unit,
        onForget: () -> Unit,
    ) {
        content.removeAllViews()
        add(statusCard(model), 0)
        model.primary?.let { add(button(it, onAction), Space.BETWEEN_GROUPS_DP) }
        model.caption?.let { add(caption(it, style.muted), Space.GROUP_DP) }
        if (model.forgetShown) add(forgetCard(onForget), Space.Phone.XL_DP)
        if (model.forgetFailed) add(caption(R.string.app_glasses_forget_failed, style.critical), Space.GROUP_DP)
    }

    private fun add(
        view: View,
        topDp: Int,
    ) {
        content.addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = style.px(topDp) })
    }

    private fun statusCard(model: GlassesPageModel): Card {
        val card = Card(context, style)
        val pad = style.px(Space.Phone.M_DP)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.setPadding(0, pad, 0, pad)
        column.addLine(context.getString(model.name), BODY, style.onSurface)
        column.addLine(context.getString(model.word), LABEL, style.muted)
        model.battery?.let {
            column.addLine(context.getString(R.string.app_glasses_battery, it.percent), LABEL, lowOrMuted(it.low))
        }
        card.addView(column, LinearLayout.LayoutParams(MATCH, WRAP))
        if (model.connecting) {
            val bar = KitProgressBar(context, style, context.getString(R.string.app_glasses_connecting_bar))
            card.addView(bar, LinearLayout.LayoutParams(MATCH, bar.layoutParams.height).apply { sides(-pad) })
        }
        return card
    }

    private fun lowOrMuted(low: Boolean): Int = if (low) style.critical else style.muted

    private fun LinearLayout.addLine(
        text: String,
        size: Pair<Int, Int>,
        colour: Int,
    ) = addView(line(text, size, colour), LinearLayout.LayoutParams(MATCH, WRAP))

    private fun button(
        primary: GlassesPrimary,
        onAction: (GlassesAction) -> Unit,
    ): KitButton {
        val look = if (primary.filled) KitButtonStyle.FILLED else KitButtonStyle.OUTLINED
        val spec = KitButtonSpec(context.getString(primary.label), look)
        return KitButton(context, style, KitAction(spec) { onAction(primary.action) })
    }

    /** The Forget card (R24): a card of its own, one 56 dp `critical` word, centred; it opens PS-51. */
    private fun forgetCard(onForget: () -> Unit): Card {
        val card = Card(context, style)
        val label = context.getString(R.string.app_glasses_forget)
        val spec = KitButtonSpec(label, KitButtonStyle.DESTRUCTIVE, enabled = true, inContainer = true)
        val forget = KitButton(context, style, KitAction(spec, onForget))
        forget.minHeight = style.px(Component.ListRow.MIN_HEIGHT_DP)
        val edge = -style.px(Space.Phone.M_DP) // the target spans the card's inner width
        card.addView(forget, LinearLayout.LayoutParams(MATCH, WRAP).apply { sides(edge) })
        return card
    }

    private fun caption(
        text: Int,
        colour: Int,
    ): TextView =
        line(context.getString(text), CAPTION, colour).apply {
            setPaddingRelative(style.px(Space.Phone.M_DP), 0, style.px(Space.Phone.M_DP), 0) // x 32..380
        }

    private fun line(
        text: String,
        size: Pair<Int, Int>,
        colour: Int,
    ): TextView = style.text(size.first, size.second, colour).apply { this.text = text }

    private fun LinearLayout.LayoutParams.sides(px: Int) {
        marginStart = px
        marginEnd = px
    }

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
        val BODY = Type.Phone.BODY_SP to Type.Phone.BODY_LINE_SP
        val LABEL = Type.Phone.LABEL_SP to Type.Phone.LABEL_LINE_SP
        val CAPTION = Type.Phone.CAPTION_SP to Type.Phone.CAPTION_LINE_SP
    }
}
