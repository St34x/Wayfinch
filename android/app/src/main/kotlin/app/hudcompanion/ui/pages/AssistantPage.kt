// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.conversation.ChatAuthor
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.shell.kit.AppBarAction
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import java.util.Date

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** What the Assistant tab asks of its owner (the variant's feed). */
internal interface AssistantHost {
    /** One typed [text] to the agent of the view [to] (All: the home agent); true = it left as a `msg.in`. */
    fun send(
        text: String,
        to: ChatFilter,
    ): Boolean

    /** The view on screen now (null: the tab is not shown); the answers it shows count as read. */
    fun showing(filter: ChatFilter?)

    /** The agent picker's switch of [lane] moved to [on]: it is stored (nothing is sent). */
    fun switched(
        lane: String,
        on: Boolean,
    )

    /** The agent picker closed: the agents it listed are seen, their `New` mark clears. */
    fun pickerClosed()
}

/**
 * PS-30 Assistant, the chat (spec assistant-chat section 5; the operator's mockup v2 of 2026-11-15): the messages of
 * the picked agent's chat from the encrypted store (oldest first; his questions as end-aligned bubbles with Sent or
 * Not sent and Retry, answers as full-width cards, each with its label line `<who> · <hh:mm>`; spoken turns the store
 * holds are listed the same way), the empty state, and the [AssistantComposer] with the agent chip. The chip picks
 * both the agent he writes to and the chat shown; one agent: no chip, everything is shown and a text goes to the home
 * agent. The list keeps its distance from the bottom across a redraw, so older pages put on top do not move it; a
 * new newest message (or another agent) scrolls to the bottom. The owner calls [render] on every change.
 */
internal class AssistantScreen(
    private val context: Context,
    private val style: KitStyle,
    private val host: AssistantHost,
) {
    private val frame =
        PageFrame(
            context,
            style,
            context.getString(R.string.app_assistant_title),
            action = AppBarAction(KitGlyph.ROBOT, context.getString(R.string.app_agents_title), ::openPicker),
        )
    private val views = AssistantViews(context, style)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val composer = AssistantComposer(context, style, views)
    private var facts = AssistantFacts()
    private var wanted: String? = null
    private var ui = assistantChatUi(facts, wanted)
    private var newest: Pair<ChatFilter, String?>? = null
    private var sheet: KitSheet? = null

    /** The open agent picker sheet, or null: the robot button's sheet, for the instrumented tests of the picker. */
    internal val agentSheet: KitSheet? get() = sheet

    /** The page: the frame, with the chip's strip layer over it. */
    val root: FrameLayout = FrameLayout(context)

    init {
        frame.addBlock(list)
        frame.addView(composer.view, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(frame, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(composer.chip.layer, FrameLayout.LayoutParams(MATCH, MATCH))
        composer.onSend = { if (send(composer.text)) composer.clear() }
        composer.onChange = { refresh() }
        composer.chip.onPick = { index ->
            wanted = ui.agents.getOrNull(index)?.lane
            render(facts)
            host.showing(ui.filter)
        }
        root.addOnAttachStateChangeListener(onScreen())
        render(facts)
    }

    /** The tab on screen tells the owner which chat it shows (its answers count as read); off screen, none. */
    private fun onScreen(): View.OnAttachStateChangeListener {
        val listener =
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    host.showing(ui.filter)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    sheet?.dismiss()
                    host.showing(null)
                }
            }
        return listener
    }

    /** The robot button: opens the agent picker over the chat; the chat redraws when the sheet has closed. */
    private fun openPicker() {
        if (sheet != null) return
        val picker = AgentPickerSheet(context, style, views, host)
        sheet =
            picker.show(facts, ui.offline) {
                sheet = null
                render(facts)
                host.showing(ui.filter)
            }
    }

    /** The robot button's name: `Agents, <n> of <m> on`, plain `Agents` while no list is known. */
    private fun agentsButtonName(): String =
        ui.switchedOn
            ?.let { context.getString(R.string.app_agents_button, it, ui.listed) }
            ?: context.getString(R.string.app_agents_title)

    /** Draws [now]; while the agent picker is open the chat behind it is not redrawn, it follows when it closes. */
    fun render(now: AssistantFacts) {
        facts = now
        if (sheet != null) return
        ui = assistantChatUi(now, wanted)
        frame.appBar.actionButton?.contentDescription = agentsButtonName()
        val column = frame.scroll.getChildAt(0)
        val fromBottom = column.height - frame.scroll.scrollY
        val shown = now.chat.shown(ui.filter)
        val last = ui.filter to shown.lastOrNull()?.id
        val toNewest = last != newest
        newest = last
        list.removeAllViews()
        if (ui.earlierUnreadable) {
            list.addView(views.caption(style.muted).apply { setText(R.string.app_assistant_earlier_unreadable) })
        }
        if (ui.empty) list.addView(views.empty())
        ui.items.forEachIndexed { index, item -> list.addView(row(item, ui.items.getOrNull(index - 1))) }
        refresh()
        frame.scroll.post { frame.scroll.scrollTo(0, if (toNewest) column.height else column.height - fromBottom) }
    }

    private fun row(
        item: AssistantItem,
        previous: AssistantItem?,
    ): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val mine = item is AssistantItem.Question
            labelOf(item)?.let { addView(labelLine(it, mine), LinearLayout.LayoutParams(MATCH, WRAP)) }
            when (item) {
                is AssistantItem.Answer -> {
                    addView(views.answerCard(item.text))
                }

                is AssistantItem.Question -> {
                    addView(views.bubble(item.text), end())
                    item.marker?.let { addView(views.marker(it) { send(item.text) }, end()) }
                }
            }
            layoutParams =
                LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = style.px(gapAboveDp(previous, item)) }
        }

    /** The label line: `You · 14:02` above his own message, `<agent> · 14:02` above an answer. */
    private fun labelLine(
        label: AssistantLabel,
        mine: Boolean,
    ): View {
        val who =
            when (val author = label.author) {
                is ChatAuthor.You -> context.getString(R.string.app_assistant_you)
                is ChatAuthor.Agent -> author.name
            }
        val time = DateFormat.getTimeFormat(context).format(Date(label.time))
        return views.caption(style.muted).apply {
            text = context.getString(R.string.app_assistant_label, who, time)
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, 0, 0, style.px(AssistantGeometry.MARKER_GAP_DP))
        }
    }

    private fun labelOf(item: AssistantItem): AssistantLabel? =
        when (item) {
            is AssistantItem.Answer -> item.label
            is AssistantItem.Question -> item.label
        }

    private fun end() = LinearLayout.LayoutParams(WRAP, WRAP).apply { gravity = Gravity.END }

    /** Sends [text] to the picked agent (or the home agent without a chip) when Send may take it; true = it left. */
    private fun send(text: String): Boolean = ui.canSend(facts, text) && host.send(text, ui.filter)

    private fun refresh() = composer.show(ui, ui.canSend(facts, composer.text))
}

/** PS-30 Assistant, a top-level page (the bottom bar below it). */
internal object AssistantPage {
    /** The chat over [host]; the owner renders every change of its facts into it (the shell's variant feed). */
    fun create(
        context: Context,
        style: KitStyle,
        host: AssistantHost,
    ): AssistantScreen = AssistantScreen(context, style, host)
}
