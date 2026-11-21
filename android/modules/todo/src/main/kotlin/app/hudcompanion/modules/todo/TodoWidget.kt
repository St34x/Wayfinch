// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.moduleapi.glance.GlyphId
import app.hudcompanion.moduleapi.widget.CardView
import app.hudcompanion.moduleapi.widget.FullView
import app.hudcompanion.moduleapi.widget.Widget
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The phone's next alarm as a local time, or null when none is set (T1.264b reads the system's next-alarm API). */
public fun interface NextAlarm {
    public fun next(): LocalDateTime?
}

private val HH_MM = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val MONTH_DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private const val WEEK = 6L

/** The card marker of an open item (firmware glyph, HW12). */
public const val MARKER: String = "\u25CB"

/**
 * The due line of `dashboard-v1.md` 3.3: `Today, 18:00`, `Tmr, 09:30`, `Fri, 10:00` within 6 days, `Nov 14, 09:30`
 * later; a past due time gets `! ` in front. 24-hour clock (the 12-hour form follows the clock setting in T1.264b).
 */
public fun dueLine(
    due: LocalDateTime,
    now: LocalDateTime,
): String {
    val days = ChronoUnit.DAYS.between(now.toLocalDate(), due.toLocalDate())
    val day =
        when {
            days == 0L -> "Today"
            days == 1L -> "Tmr"
            days in -WEEK..WEEK -> due.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
            else -> due.format(MONTH_DAY)
        }
    return (if (due.isBefore(now)) "! " else "") + "$day, ${due.format(HH_MM)}"
}

/**
 * The to-do widget for `dashboard.cards` (T1.269a): row 1 `Alarm 07:00` when an alarm is set, then each open item as
 * `○ title` with its due line indented by two spaces. The card and the full view hold the same rows; the compositor
 * cuts them to the card's lines and marks the cut.
 */
public class TodoWidget(
    private val book: TodoBook,
    private val alarm: NextAlarm,
    private val now: () -> LocalDateTime,
) : Widget {
    override fun card(lines: Int): CardView = CardView(rows())

    override fun full(): FullView = FullView(rows())

    private fun rows(): List<String> {
        val time = now()
        val alarmRow = alarm.next()?.let { listOf("Alarm ${it.format(HH_MM)}") }.orEmpty()
        return alarmRow +
            book.list.open.flatMap { item ->
                listOf("$MARKER ${item.title}") + listOfNotNull(item.due?.let { "  " + dueLine(it, time) })
            }
    }
}

/** The two glances (SAT-DT-264-07): the alarm time `07:00` and the open count `3`; never a title. */
internal fun publishGlances(
    port: GlancePort,
    list: TodoList,
    alarm: LocalDateTime?,
) {
    port.publish(KIND_ALARM, alarm?.let { GlanceValue(GlyphId.ALARM, it.format(HH_MM)) })
    port.publish(KIND_OPEN, GlanceValue(GlyphId.LIST, list.open.size.toString()))
}
