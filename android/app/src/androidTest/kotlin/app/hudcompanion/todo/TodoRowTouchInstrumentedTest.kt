// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.all
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import app.hudcompanion.ui.todo.TodoRowView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * PD-07 touch path on the emulator, with real pointer events (no accessibility action): a swipe sideways past half a
 * row deletes the item, a shorter one leaves it, and a long press then a vertical drag moves it. The store is the real
 * sealed one; every title carries a run-time tag so the test reads only its own items.
 */
class TodoRowTouchInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val tag = "qa-touch-" + System.nanoTime() + "-"

    @After
    fun removeOurItems() {
        val book = TodoEntry.get(rig.target).book
        book.list.items
            .filter { it.title.startsWith(tag) }
            .forEach { gone -> book.edit { it.delete(gone.id) } }
    }

    private fun mine(): List<String> =
        TodoEntry
            .get(rig.target)
            .book.list.open
            .map { it.title }
            .filter { it.startsWith(tag) }

    private fun seed(vararg names: String): ShellActivity {
        val book = TodoEntry.get(rig.target).book
        names.forEach { name -> book.edit { it.add(tag + name, null) } }
        return rig.show().also { rig.open(it, PageId.TODO) }
    }

    private fun await(
        what: String,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out waiting for: $what; ours now: ${mine()}", check())
    }

    private fun rowOf(
        activity: ShellActivity,
        name: String,
    ): TodoRowView =
        rig.onMain {
            val row = rig.page(activity).all<TodoRowView>().single { it.titleView.text.toString() == tag + name }
            row.requestRectangleOnScreen(android.graphics.Rect(0, 0, row.width, row.height))
            row
        }

    /** Where a finger rests on [row]: [share] of its width from the left (the title side, never the Done button). */
    private fun spot(
        row: TodoRowView,
        share: Float,
    ): Pair<Float, Float> {
        val at = IntArray(2)
        rig.onMain { row.getLocationOnScreen(at) }
        return (at[0] + row.width * share) to (at[1] + row.height / 2f)
    }

    private fun send(
        down: Long,
        action: Int,
        point: Pair<Float, Float>,
    ) = instrumentation.sendPointerSync(
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0),
    )

    /** One finger: down at [from], held [holdMs], moved in steps to [to], up. */
    private fun finger(
        from: Pair<Float, Float>,
        to: Pair<Float, Float>,
        holdMs: Long = 0,
    ) {
        val down = SystemClock.uptimeMillis()
        send(down, MotionEvent.ACTION_DOWN, from)
        if (holdMs > 0) Thread.sleep(holdMs)
        for (i in 1..STEPS) {
            val x = from.first + (to.first - from.first) * i / STEPS
            val y = from.second + (to.second - from.second) * i / STEPS
            send(down, MotionEvent.ACTION_MOVE, x to y)
            Thread.sleep(MOVE_MS)
        }
        send(down, MotionEvent.ACTION_UP, to)
        rig.settle()
    }

    @Test
    fun a_swipe_past_half_the_row_deletes_the_item() {
        val activity = seed("keep", "swipe")
        val row = rowOf(activity, "swipe")
        val from = spot(row, 0.2f)
        finger(from, (from.first + row.width * 0.7f) to from.second)
        await("the swiped item to be deleted") { mine() == listOf(tag + "keep") }
        await("the swiped row to leave the page") {
            rig.onMain { rig.page(activity).all<TodoRowView>().none { it.titleView.text.toString() == tag + "swipe" } }
        }
    }

    @Test
    fun a_swipe_of_less_than_half_the_row_leaves_the_item() {
        val activity = seed("short")
        val row = rowOf(activity, "short")
        val from = spot(row, 0.2f)
        finger(from, (from.first + row.width * 0.3f) to from.second)
        Thread.sleep(SETTLE_AFTER_MS)
        assertEquals(listOf(tag + "short"), mine())
        val rows = rig.onMain { rig.page(activity).all<TodoRowView>().map { it.titleView.text.toString() } }
        assertEquals(1, rows.count { it == tag + "short" })
    }

    @Test
    fun a_long_press_then_a_drag_down_moves_the_item_one_place() {
        val activity = seed("a", "b", "c")
        val row = rowOf(activity, "a")
        val from = spot(row, 0.2f)
        val hold = ViewConfiguration.getLongPressTimeout() + LIFT_EXTRA_MS
        finger(from, from.first to (from.second + row.height * 1.1f), hold)
        await("a to sit after b") { mine() == listOf(tag + "b", tag + "a", tag + "c") }
    }

    @Test
    fun a_move_without_the_long_press_does_not_reorder() {
        val activity = seed("a", "b")
        val row = rowOf(activity, "a")
        val from = spot(row, 0.2f)
        finger(from, from.first to (from.second + row.height * 1.1f))
        Thread.sleep(SETTLE_AFTER_MS)
        assertEquals(listOf(tag + "a", tag + "b"), mine())
    }

    private fun lastRowFullyVisible(activity: ShellActivity): Boolean =
        rig.onMain {
            val frame = rig.page(activity)
            val all = frame.all<TodoRowView>()
            val rows = all.filter { it.titleView.text.startsWith(tag) }
            val last = rows.maxByOrNull { it.titleView.text.toString() }
            val area = android.graphics.Rect()
            frame.scroll.getGlobalVisibleRect(area)
            val seen = android.graphics.Rect()
            val shown = last != null && last.getGlobalVisibleRect(seen)
            shown && seen.height() >= checkNotNull(last).height && seen.bottom <= area.bottom
        }

    /** At 360 dp and font 2.0 a long list overflows; a swipe scrolls the page to its end and the last row shows. */
    @Test
    fun zz_the_last_row_is_reached_by_scrolling_at_360dp_and_font_200() {
        val book = TodoEntry.get(rig.target).book
        (1..SCROLL_ITEMS).forEach { n -> book.edit { it.add(tag + "z%02d".format(n), null) } }
        val activity = rig.show(Viewport.SMALL_200)
        rig.open(activity, PageId.TODO)
        rig.settle()
        val scroll = rig.page(activity).scroll
        assertTrue("the long list must overflow the page", rig.onMain { scroll.canScrollVertically(1) })
        assertTrue("the last row is fully visible before scrolling", !lastRowFullyVisible(activity))
        val at = IntArray(2)
        rig.onMain { scroll.getLocationOnScreen(at) }
        val x = at[0] + scroll.width / 2
        val top = at[1] + scroll.height / 4
        val bottom = at[1] + scroll.height * 3 / 4
        var swipes = 0
        while (rig.onMain { scroll.canScrollVertically(1) } && swipes < MAX_SWIPES) {
            display.shell("input swipe $x $bottom $x $top 250")
            rig.settle()
            swipes++
        }
        assertEquals("the page must reach its end", false, rig.onMain { scroll.canScrollVertically(1) })
        assertTrue("after $swipes swipes the last row is not fully visible", lastRowFullyVisible(activity))
        ScreenConformance().inspect(activity, "t1264b-qa-scrolled", Viewport.SMALL_200, logcat = true)
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        const val SCROLL_ITEMS = 9
        const val MAX_SWIPES = 12
        const val HOLD_MS = 45_000L
        const val WAIT_MS = 10_000L
        const val POLL_MS = 250L
        const val STEPS = 12
        const val MOVE_MS = 20L
        const val LIFT_EXTRA_MS = 300L
        const val SETTLE_AFTER_MS = 800L
    }
}
