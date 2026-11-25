// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.PersistableBundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitEmptySpec
import app.hudcompanion.shell.kit.KitEmptyState
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/**
 * The views of the message list of PS-30 (T1.384c): a question bubble, an answer card, the marker, the empty state.
 * Both message views show their text as Markdown through the one [ChatMarkdown]; the text itself stays as received.
 */
internal class AssistantViews(
    private val context: Context,
    private val style: KitStyle,
) {
    private val markdown = ChatMarkdown(context, style)

    private fun body(color: Int) = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, color)

    /** A `caption` line in [color] (the label line above a message, the composer's notices; spec section 5). */
    fun caption(color: Int): TextView = style.text(Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, color)

    /** The set's [glyph] in [colour], [sizeDp] square, as a sized decorative view. */
    private fun glyph(
        glyph: KitGlyph,
        colour: Int,
        sizeDp: Int,
    ): Pair<View, LinearLayout.LayoutParams> {
        val box = style.px(sizeDp)
        val view =
            View(context).apply {
                background = glyph.drawable(style, colour)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        return view to LinearLayout.LayoutParams(box, box)
    }

    /** The end-aligned bubble (2a): `surface_variant`, radius 12, at most 80 % of the content width. */
    fun bubble(text: String): View =
        body(style.onSurface).apply {
            markdown.show(this, text, inBubble = true)
            contentDescription = context.getString(R.string.app_assistant_asked, text)
            val contentDp = context.resources.configuration.screenWidthDp - 2 * Space.Phone.MARGIN_DP
            maxWidth = style.px(AssistantGeometry.bubbleMaxDp(contentDp))
            val side = style.px(AssistantGeometry.BUBBLE_SIDE_DP)
            val vertical = style.px(AssistantGeometry.BUBBLE_VERTICAL_DP)
            setPadding(side, vertical, side, vertical)
            background =
                GradientDrawable().apply {
                    setColor(style.surfaceVariant)
                    cornerRadius = style.px(AssistantGeometry.BUBBLE_RADIUS_DP).toFloat()
                }
        }

    /**
     * The full-width answer card (2b); a long press copies the answer as received, the Markdown source (marked
     * sensitive for the clipboard preview), on the card and on the words alike, so a press on a link copies and
     * never opens it.
     */
    fun answerCard(
        text: String,
        files: List<View> = emptyList(),
    ): View =
        Card(context, style).apply {
            val pad = style.px(Space.Phone.MARGIN_DP)
            // a file answer: the caption (when the agent sent text) above one row per file (attachments UX step 12)
            if (text.isNotEmpty() || files.isEmpty()) {
                val words = body(style.onSurface)
                if (markdown.show(words, text)) words.setOnLongClickListener { copy(text) }
                if (files.isEmpty()) words.setPadding(0, pad, 0, pad) else words.setPadding(0, pad, 0, 0)
                addView(words)
            }
            files.forEach { addView(it) }
            contentDescription = context.getString(R.string.app_assistant_answer, text)
            setOnLongClickListener { copy(text) }
        }

    /** The line under the last question (2c), end-aligned, 4 below it: Sent, or Not sent with the reason and Retry. */
    fun marker(
        marker: AssistantMarker,
        onRetry: () -> Unit,
    ): View =
        LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, style.px(AssistantGeometry.MARKER_GAP_DP), 0, 0)
            when (marker) {
                AssistantMarker.Sent -> {
                    addView(caption(style.muted).apply { setText(R.string.app_assistant_sent) })
                }

                is AssistantMarker.NotSent -> {
                    val (icon, size) = glyph(KitGlyph.WARNING, style.critical, AssistantGeometry.MARKER_ICON_DP)
                    size.marginEnd = style.px(Space.TEXT_GAP_DP)
                    addView(icon, size)
                    addView(caption(style.critical).apply { text = notSent(marker.why) })
                    val label = context.getString(R.string.app_assistant_retry)
                    addView(KitButton(context, style, KitAction(KitButtonSpec(label, KitButtonStyle.TEXT), onRetry)))
                }
            }
        }

    /**
     * The offline caption (`muted`, above the composer): no text can leave until the link is back. The 16 dp side
     * margin is the owner's layout margin ([AssistantComposer]), not padding: a view's bounds include its padding, and
     * the shell's margin rule measures bounds (a padded full-width caption sat 0 dp from both window edges).
     */
    fun offlineCaption(): TextView =
        caption(style.muted).apply {
            setText(R.string.app_assistant_offline)
            setPadding(0, 0, 0, style.px(Space.GROUP_DP))
        }

    /** The empty state: the kit's one [KitEmptyState], a heading and a grey line, no picture and no button. */
    fun empty(): View =
        KitEmptyState(
            context,
            style,
            KitEmptySpec(
                context.getString(R.string.app_assistant_empty_title),
                context.getString(R.string.app_assistant_empty_body),
            ),
        )

    private fun notSent(why: RefusalWords): String =
        context.getString(R.string.app_assistant_not_sent, context.getString(refusalWordRes(why)))

    private fun copy(text: String): Boolean {
        val clip = ClipData.newPlainText("", text)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        return true
    }
}
