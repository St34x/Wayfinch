// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.view.View
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.modules.todo.Refusal
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonPair
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitEmptySpec
import app.hudcompanion.shell.kit.KitEmptyState
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.todo.TodoEntry
import app.hudcompanion.ui.todo.RowActions
import app.hudcompanion.ui.todo.TodoEditor
import app.hudcompanion.ui.todo.TodoRowView
import app.hudcompanion.ui.todo.message
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * PD-07 To-do list (T1.264b), a sub-page of Home: the read-only `Next alarm` row (shown only while the phone has an
 * alarm; it follows the system's change broadcast), a field and buttons to add an item with an optional due time, and
 * the open items (`Done` ticks one: done and hidden; swipe sideways deletes; long press and drag reorders).
 *
 * Every edit goes through the process's one [TodoBook][app.hudcompanion.modules.todo.TodoBook] ([TodoEntry.book],
 * SEC S1): the page builds no book. The entry opens and every edit runs off the main thread (the store is sealed
 * storage); the page watches the entry only while it is attached and draws again after every list or alarm change,
 * including the revocation's wipe. Item titles are shown here and nowhere else: nothing is logged.
 */
internal class TodoPage(
    private val context: Context,
    private val style: KitStyle,
    onBack: () -> Unit,
    private val entryOf: (Context) -> TodoEntry = { TodoEntry.get(it) },
) {
    val frame: PageFrame = PageFrame(context, style, context.getString(R.string.module_todo_name), onBack)
    internal val field = KitField(context, style, context.getString(R.string.app_todo_add_label))
    private val alarmHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val listHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var due: LocalTime? = null
    private var editor: TodoEditor? = null
    private var entry: TodoEntry? = null
    private var unwatch: () -> Unit = {}
    private val buttons =
        KitButtonPair(
            context,
            style,
            outlined(context, R.string.app_todo_due, ::pickDue),
            KitAction(KitButtonSpec(context.getString(R.string.app_todo_add)), ::add),
        )
    private val actions =
        RowActions(
            done = { id -> edit { it.tick(id) } },
            delete = { id -> edit { it.delete(id) } },
            shift = { id, steps -> edit { it.shift(id, steps) } },
        )

    init {
        frame.addBlock(alarmHost)
        frame.addBlock(field)
        frame.addBlock(buttons)
        frame.addSection(context.getString(R.string.app_todo_section))
        frame.addBlock(listHost)
        draw()
        frame.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = background(::bind)

                override fun onViewDetachedFromWindow(v: View) = unwatch().also { unwatch = {} }
            },
        )
    }

    /** Off the main thread: the entry (the first call opens the sealed store), then watch it and draw. */
    private fun bind() {
        val opened = entryOf(context)
        val old = unwatch
        entry = opened
        editor = TodoEditor(opened.book)
        unwatch = opened.watch { frame.post(::draw) }
        old()
        if (!frame.isAttachedToWindow) unwatch().also { unwatch = {} } // detached while the store opened
        frame.post(::draw)
    }

    private fun add() {
        val title = field.value
        val time = due
        val ready = editor ?: return
        background {
            val refusal = ready.add(title, time)
            frame.post { if (refusal == null) added() else report(refusal) }
        }
    }

    private fun added() {
        field.error = null
        field.value = ""
        due = null
        showDue()
    }

    private fun edit(change: (TodoEditor) -> Refusal?) {
        val ready = editor ?: return
        background { change(ready)?.let { refusal -> frame.post { report(refusal) } } }
    }

    private fun report(refusal: Refusal) {
        field.error = context.getString(refusal.message())
    }

    /** The due button picks a time of day; once one is set the same button removes it. */
    private fun pickDue() {
        if (due != null) {
            due = null
            showDue()
            return
        }
        val now = LocalTime.now()
        TimePickerDialog(
            context,
            { _, hour, minute ->
                due = LocalTime.of(hour, minute)
                showDue()
            },
            now.hour,
            now.minute,
            DateFormat.is24HourFormat(context),
        ).show()
    }

    private fun showDue() {
        val set = due
        buttons.secondaryButton.text =
            if (set == null) {
                context.getString(R.string.app_todo_due)
            } else {
                context.getString(R.string.app_todo_due_remove, HH_MM.format(set))
            }
    }

    /** Main thread: the alarm row and the open items as they are now. */
    private fun draw() {
        drawAlarm()
        listHost.removeAllViews()
        val rows = editor?.rows().orEmpty()
        if (rows.isEmpty()) {
            val words =
                KitEmptySpec(
                    context.getString(R.string.app_todo_empty),
                    context.getString(R.string.app_todo_empty_body),
                )
            listHost.addView(KitEmptyState(context, style, words))
            return
        }
        val card = Card(context, style)
        rows.forEach { card.addRow(TodoRowView(context, style, it, actions)) }
        listHost.addView(card)
    }

    private fun drawAlarm() {
        alarmHost.removeAllViews()
        val next = entry?.nextAlarm()
        alarmHost.visibility = if (next == null) View.GONE else View.VISIBLE
        if (next == null) return
        val content =
            RowContent(
                context.getString(R.string.app_todo_alarm_title),
                summary = context.getString(R.string.app_todo_alarm_note),
                trailing = RowTrailing.Value(HH_MM.format(next)),
            )
        alarmHost.addView(Card(context, style).also { it.addRow(ListRow(context, style, content)) })
    }

    private companion object {
        val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

private fun outlined(
    context: Context,
    label: Int,
    click: () -> Unit,
) = KitAction(KitButtonSpec(context.getString(label), KitButtonStyle.OUTLINED), click)

private fun background(work: () -> Unit) = Thread(work, "todo-page").start()
