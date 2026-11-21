// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitAgentChip
import app.hudcompanion.shell.kit.KitAgentSpec
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val FULL_PERCENT = 100
private const val PERCENT = 100f

/**
 * The bottom of the chat (the operator's mockup v2 of 2026-11-15): the notice line (offline, or an agent this phone
 * cannot write to), the agent chip at the right in its band directly above the input (from two agents on; one agent:
 * no chip, nothing above Send), and the input full width between the 16 dp margins with Send, today's paper plane,
 * inside its right end and no panel behind it. The hint names the picked agent (`Message <agent>`). Focus order: the
 * field, the chip, Send. The owner sets [onSend] (a tap on an enabled Send) and [onChange] (every typed change).
 */
internal class AssistantComposer(
    private val context: Context,
    private val style: KitStyle,
    views: AssistantViews,
) {
    // the typed question stays out of the saved instance state (the system keeps that across process death)
    val entry =
        KitField(context, style, context.getString(R.string.app_assistant_hint), sensitive = true).apply {
            floatingLabel = false
        }
    val chip = KitAgentChip(context, style).apply { id = View.generateViewId() }
    private val send = FrameLayout(context).apply { id = View.generateViewId() }
    private val notice = views.offlineCaption()

    var onSend: () -> Unit = {}
    var onChange: () -> Unit = {}

    /** The notice, the chip band and the field, to add under the message list. */
    val view: View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val margin = style.px(AssistantGeometry.MARGIN_DP)
            addView(notice, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(margin, 0, margin, 0) })
            val chipAt =
                LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    gravity = Gravity.END
                    marginEnd = margin
                }
            addView(chip, chipAt)
            val below = style.px(AssistantGeometry.COMPOSER_BOTTOM_DP)
            addView(entry, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(margin, 0, margin, below) })
        }

    /** The typed text. */
    val text: String get() = entry.value

    /** Empties the field after a text left (the message is in the list now). */
    fun clear() = entry.input.text.clear()

    init {
        val plane = style.px(AssistantGeometry.SEND_GLYPH_DP)
        send.contentDescription = context.getString(R.string.app_assistant_send)
        send.background = style.ripple()
        send.foreground = style.focusRing(style.px(AssistantGeometry.BUBBLE_RADIUS_DP).toFloat())
        send.isFocusable = true
        send.addView(
            AssistantGlyph(context, style, AssistantGlyph.Kind.SEND, style.accent),
            FrameLayout.LayoutParams(plane, plane, Gravity.CENTER),
        )
        send.setOnClickListener { if (send.isEnabled) onSend() }
        entry.trailing = send
        entry.onChange = { onChange() }
        chip.accessibilityTraversalAfter = entry.input.id
        send.accessibilityTraversalAfter = chip.id
    }

    /** Draws [ui]: the notice, the chip, the hint naming the picked agent, the field and Send on or off. */
    fun show(
        ui: AssistantChatUi,
        sendable: Boolean,
    ) {
        val agent = ui.agent
        if (ui.offline) {
            notice.setText(R.string.app_assistant_offline)
        } else if (agent != null && !ui.writable) {
            notice.text = context.getString(R.string.app_assistant_read_only, agent.displayName)
        }
        notice.visibility = if (ui.offline || !ui.writable) View.VISIBLE else View.GONE
        chip.spec = KitAgentSpec(ui.agents.map { it.displayName }, ui.picked)
        entry.labelView.text =
            agent?.let { context.getString(R.string.app_assistant_hint_agent, it.displayName) }
                ?: context.getString(R.string.app_assistant_hint)
        entry.input.isEnabled = ui.writable
        send.isEnabled = sendable
        send.alpha = (if (sendable) FULL_PERCENT else AssistantGeometry.SEND_DISABLED_PERCENT) / PERCENT
    }
}
