// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.todo

import androidx.annotation.StringRes
import app.hudcompanion.R
import app.hudcompanion.modules.todo.Edit
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.modules.todo.TodoBook
import app.hudcompanion.modules.todo.dueLine
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

/** One open item as the PD-07 list shows it: its title and, when it has a due time, the due line (`Today, 18:00`). */
internal data class TodoRow(
    val id: Long,
    val title: String,
    val due: String?,
)

/**
 * What the PD-07 editor does to the list (T1.264b), Android-free: every change goes through the process's one
 * [TodoBook] (SEC S1), never a second book, and the book's refusals come back as a [Refusal] for the page to word.
 * The rows are the OPEN items in the user's order: a ticked item is done and hidden, a delete removes it.
 */
internal class TodoEditor(
    private val book: TodoBook,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    fun rows(): List<TodoRow> =
        book.list.open.map { item -> TodoRow(item.id, item.title, item.due?.let { dueLine(it, now()) }) }

    /** Adds [title] at the end; [due] is a time of day, taken as the next time it is that time ([nextOccurrence]). */
    fun add(
        title: String,
        due: LocalTime?,
    ): Refusal? = book.edit { it.add(title, due?.let { time -> nextOccurrence(time, now()) }) }.refusal()

    /** Ticks [id]: done, so hidden here, on the card and in the open count. */
    fun tick(id: Long): Refusal? = book.edit { it.tick(id) }.refusal()

    fun delete(id: Long): Refusal? = book.edit { it.delete(id) }.refusal()

    /** Moves the open item [id] by [steps] places among the open items (negative: up); cut at both ends. */
    fun shift(
        id: Long,
        steps: Int,
    ): Refusal? =
        book
            .edit { list ->
                val open = list.open
                val from = open.indexOfFirst { it.id == id }
                if (from < 0) return@edit list.move(id, 0) // the list's own NO_SUCH_ITEM answer
                val target = open[(from + steps).coerceIn(0, open.lastIndex)]
                list.move(id, list.items.indexOfFirst { it.id == target.id })
            }.refusal()

    private fun Edit.refusal(): Refusal? = (this as? Edit.Refused)?.reason
}

/** The next moment at [time]: today when it is still ahead of [now] (to the minute), else tomorrow. */
internal fun nextOccurrence(
    time: LocalTime,
    now: LocalDateTime,
): LocalDateTime {
    val today = now.toLocalDate().atTime(time)
    return if (today.isAfter(now)) today else today.plusDays(1)
}

/** The words for a refusal (string resources; a refusal is never silent). */
@StringRes
internal fun Refusal.message(): Int =
    when (this) {
        Refusal.TITLE_BLANK -> R.string.app_todo_err_blank
        Refusal.TITLE_TOO_LONG -> R.string.app_todo_err_too_long
        Refusal.LIST_FULL -> R.string.app_todo_err_full
        Refusal.NO_SUCH_ITEM -> R.string.app_todo_err_gone
        Refusal.NOT_STORED -> R.string.app_todo_err_not_stored
    }

/** A swipe ends in a delete once the row has moved at least this share of its width, either way. */
internal const val SWIPE_DELETE_SHARE = 0.5f

/**
 * The row's offset after one move: the finger's travel since the down event. [local] is the move's position in the
 * row's own coordinates, and Android maps a touch into a child through the child's inverse matrix, so [local] already
 * contains the [offset] set one move earlier. The travel is therefore `offset + local - down`; `local - down` alone
 * would make the row trail at about half the finger's speed (QA-264b).
 */
internal fun followOffset(
    offset: Float,
    local: Float,
    down: Float,
): Float = offset + (local - down)

/** True when a horizontal move of [dx] over a row [width] wide deletes it. */
internal fun swipeDeletes(
    dx: Float,
    width: Int,
): Boolean = width > 0 && abs(dx) >= width * SWIPE_DELETE_SHARE

/** How many places a vertical drag of [dy] over rows [rowHeight] high moves the row (rounded to the nearest row). */
internal fun dragSteps(
    dy: Float,
    rowHeight: Int,
): Int = if (rowHeight <= 0) 0 else (dy / rowHeight).roundToInt()
