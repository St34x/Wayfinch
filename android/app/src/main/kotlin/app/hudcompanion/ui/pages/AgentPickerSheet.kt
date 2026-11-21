// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.text.SpannableStringBuilder
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.conversation.AgentPicker
import app.hudcompanion.conversation.AgentPicks
import app.hudcompanion.conversation.PickerLock
import app.hudcompanion.conversation.PickerRow
import app.hudcompanion.shell.kit.KitEmptySpec
import app.hudcompanion.shell.kit.KitEmptyState
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.markedLead
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * The agent picker (the robot button of the Assistant's top bar, operator decisions of 2026-11-17): a [KitSheet] titled
 * `Agents` with one row straight on the sheet per agent of the server's list (the home agent first, then the server's
 * order): the name, the `about` line when the server sent one, the switch at the end. The home agent's switch is locked
 * on (only the switch is dimmed, a hint line says why); the last agent on is locked the same way; a new agent is off
 * and says `New` at the start of its line until the sheet has been opened and closed with it listed. A switch is
 * written when it moves ([AssistantHost.switched]), sends nothing and needs no button: a tap on the page behind or Back
 * closes the sheet ([AssistantHost.pickerClosed]). With no list yet the sheet says so (the kit's empty state); offline
 * it opens the last known list and says so; with one agent it says the server offers one.
 */
internal class AgentPickerSheet(
    private val context: Context,
    private val style: KitStyle,
    private val views: AssistantViews,
    private val host: AssistantHost,
) {
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val shown = mutableMapOf<String, Pair<ListRow, PickerLock>>()
    private var picks = AgentPicks()
    private var home: String? = null

    /** Opens the sheet over [facts] ([offline]: no link now); [onClosed] runs when it is gone, however it closed. */
    fun show(
        facts: AssistantFacts,
        offline: Boolean,
        onClosed: () -> Unit,
    ): KitSheet {
        picks = facts.chat.picks
        home = facts.chat.homeLane
        val picker = facts.chat.picker
        if (picker == null) column.addView(empty()) else fill(picker, offline)
        val spec = KitSheetSpec(title = context.getString(R.string.app_agents_title), content = column)
        return KitSheet(context, style, spec).also { sheet ->
            sheet.setOnDismissListener {
                host.pickerClosed()
                onClosed()
            }
            sheet.show()
        }
    }

    private fun empty(): View =
        KitEmptyState(
            context,
            style,
            KitEmptySpec(
                context.getString(R.string.app_agents_empty_title),
                context.getString(R.string.app_agents_empty_body),
            ),
        )

    private fun fill(
        picker: AgentPicker,
        offline: Boolean,
    ) {
        val notice =
            when {
                offline -> R.string.app_agents_offline
                picker.rows.size == 1 -> R.string.app_agents_single
                else -> null
            }
        notice?.let {
            val line = views.caption(style.muted).apply { setText(it) }
            column.addView(line, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        picker.rows.forEach { row ->
            val view = rowView(row)
            shown[row.lane] = view to row.lock
            column.addView(view, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun rowView(row: PickerRow): ListRow {
        val trailing =
            RowSwitch(
                checked = row.on,
                onChange = { moved(row.lane, it) },
                locked = row.lock != PickerLock.NONE,
                stateWords = false,
            )
        return ListRow(context, style, RowContent(row.title, summaryOf(row), trailing = trailing))
    }

    /** `New · <about>` or `New`, then the hint of a locked row on its own line; null when there is nothing to say. */
    private fun summaryOf(row: PickerRow): CharSequence? {
        val lead: CharSequence? = if (row.isNew) markedNew(row.about) else row.about
        val hint =
            when (row.lock) {
                PickerLock.HOME -> context.getString(R.string.app_agents_home_hint)
                PickerLock.LAST_ON -> context.getString(R.string.app_agents_last_on)
                PickerLock.NONE -> null
            }
        return listOfNotNull(lead, hint).takeIf { it.isNotEmpty() }?.let(::joined)
    }

    /** The word `New` in bold at the start of the line, followed by the agent's `about` when it has one. */
    private fun markedNew(about: String?): CharSequence {
        val word = context.getString(R.string.app_agents_new)
        val text = about?.let { context.getString(R.string.app_agents_new_summary, it) } ?: word
        return style.markedLead(text, word.length)
    }

    /** The parts with a line break between them (the spans of a part survive). */
    private fun joined(parts: List<CharSequence>): CharSequence {
        val text = SpannableStringBuilder()
        parts.forEachIndexed { index, part ->
            if (index > 0) text.append('\n')
            text.append(part)
        }
        return text
    }

    /** A switch moved: write it, and redraw the one row whose lock the move changed (the last one on, or no longer). */
    private fun moved(
        lane: String,
        value: Boolean,
    ) {
        picks = AgentPicker(picks, home).switched(lane, value)
        host.switched(lane, value)
        AgentPicker(picks, home).rows.forEach { row ->
            val (view, lock) = shown.getValue(row.lane)
            if (lock != row.lock) replace(view, row)
        }
    }

    private fun replace(
        old: ListRow,
        row: PickerRow,
    ) {
        val at = column.indexOfChild(old)
        val fresh = rowView(row)
        column.removeViewAt(at)
        column.addView(fresh, at, LinearLayout.LayoutParams(MATCH, WRAP))
        shown[row.lane] = fresh to row.lock
    }
}
