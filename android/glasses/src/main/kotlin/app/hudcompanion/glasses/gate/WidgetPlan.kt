// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.core.settings.WidgetEmptyMode

/**
 * What one [WidgetRun] sends (WIDGET-HIDE-EMPTY): the widget [order] of the settings frame and the list [items]
 * (empty = no list frame). Taken from the app's entries at S2.
 */
internal class WidgetPlan(
    val order: List<Int>,
    val items: List<WidgetEntry>,
) {
    internal companion object {
        /** Before the first S2: Reminders in the order and the test entry. */
        val INITIAL: WidgetPlan = WidgetPlan(listOf(WidgetFrames.REMINDERS), listOf(WidgetEntries.TEST))

        /** The entries (or `No tasks`, or none) and the order: Reminders kept with a list to send, out without. */
        fun of(
            entries: WidgetEntries,
            now: WidgetChoice,
        ): WidgetPlan {
            val known = entries.order
            val full = if (WidgetFrames.REMINDERS in known) known else known + WidgetFrames.REMINDERS
            val noTasks = now.emptyMode == WidgetEmptyMode.NO_TASKS
            val items = entries.all().ifEmpty { if (noTasks) listOf(WidgetEntries.NO_TASKS) else emptyList() }
            return WidgetPlan(if (items.isEmpty()) full - WidgetFrames.REMINDERS else full, items)
        }
    }
}
