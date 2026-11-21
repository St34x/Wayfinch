// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.todo

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import app.hudcompanion.R
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import kotlin.math.abs

/** What the user can do to one row; the page runs each on its own thread and draws the list again. */
internal class RowActions(
    val done: (Long) -> Unit,
    val delete: (Long) -> Unit,
    val shift: (Long, Int) -> Unit,
)

/** The `Done` button at the end of a to-do row: a text button in the card that marks [item] done. */
private fun doneTrailing(
    context: Context,
    item: TodoRow,
    actions: RowActions,
): RowTrailing.Action {
    val spec = KitButtonSpec(context.getString(R.string.app_todo_done), KitButtonStyle.TEXT, inContainer = true)
    return RowTrailing.Action(KitAction(spec) { actions.done(item.id) })
}

/**
 * One open item of PD-07: title, the due line under it, and a `Done` button (tick = done and hidden). A swipe sideways
 * past half the row deletes it, a long press then a vertical drag moves it ([dragSteps] places), and TalkBack gets the
 * same three as actions (Delete, Move up, Move down), so no gesture is the only way. The row follows the finger while
 * it moves and snaps back when the gesture ends without a decision.
 */
internal class TodoRowView(
    context: Context,
    style: KitStyle,
    private val item: TodoRow,
    private val actions: RowActions,
) : ListRow(
        context,
        style,
        RowContent(item.title, summary = item.due, trailing = doneTrailing(context, item, actions)),
    ) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var mode = Mode.IDLE
    private val lift = Runnable { start(Mode.DRAG) }

    private enum class Mode { IDLE, SWIPE, DRAG }

    init {
        val labels = listOf(R.string.app_todo_delete, R.string.app_todo_move_up, R.string.app_todo_move_down)
        val calls = listOf({ actions.delete(item.id) }, { actions.shift(item.id, -1) }, { actions.shift(item.id, 1) })
        labels.zip(calls).forEach { (label, call) ->
            ViewCompat.addAccessibilityAction(this, context.getString(label)) { _, _ ->
                call()
                true
            }
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> if (mode == Mode.IDLE) decide(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(lift)
        }
        return mode != Mode.IDLE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> follow(event)
            MotionEvent.ACTION_UP -> finish()
            MotionEvent.ACTION_CANCEL -> settle()
        }
        return true
    }

    private fun begin(event: MotionEvent) {
        downX = event.x
        downY = event.y
        postDelayed(lift, ViewConfiguration.getLongPressTimeout().toLong())
    }

    /** The first move past the slop: sideways is a swipe, up or down cancels the pending lift (the list scrolls). */
    private fun decide(event: MotionEvent) {
        val dx = event.x - downX
        val dy = event.y - downY
        if (abs(dx) > slop && abs(dx) > abs(dy)) {
            start(Mode.SWIPE)
        } else if (abs(dy) > slop) {
            removeCallbacks(lift)
        }
    }

    private fun start(next: Mode) {
        removeCallbacks(lift)
        mode = next
        parent?.requestDisallowInterceptTouchEvent(true)
        if (next == Mode.DRAG) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun follow(event: MotionEvent) {
        if (mode == Mode.IDLE) decide(event)
        when (mode) {
            Mode.SWIPE -> translationX = followOffset(translationX, event.x, downX)
            Mode.DRAG -> translationY = followOffset(translationY, event.y, downY)
            Mode.IDLE -> Unit
        }
    }

    private fun finish() {
        val done = mode
        val dx = translationX
        val dy = translationY
        settle()
        when {
            done == Mode.SWIPE && swipeDeletes(dx, width) -> actions.delete(item.id)
            done == Mode.DRAG -> dragSteps(dy, height).takeIf { it != 0 }?.let { actions.shift(item.id, it) }
        }
    }

    private fun settle() {
        removeCallbacks(lift)
        mode = Mode.IDLE
        translationX = 0f
        translationY = 0f
    }
}
