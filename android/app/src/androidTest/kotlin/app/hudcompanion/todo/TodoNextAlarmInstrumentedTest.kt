// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import app.hudcompanion.ui.todo.TodoRowView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * T1.264b on the emulator: PD-07 in the real shell. The `Next alarm` row appears when the system gets an alarm and
 * is gone when it is cancelled (the acceptance line of T1.264: the next alarm row appears and disappears with the
 * system alarm), the Home row `To-do list` opens the page with a real tap, and an item added in the page is a row
 * and, deleted, is gone again (the entry opens and edits off the main thread over the real sealed store).
 */
class TodoNextAlarmInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private val alarms = rig.target.getSystemService(AlarmManager::class.java)
    private val operation: PendingIntent =
        PendingIntent.getBroadcast(
            rig.target,
            0,
            Intent("app.hudcompanion.test.TODO_ALARM").setPackage(rig.target.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )

    @After
    fun cancelOurAlarm() {
        alarms.cancel(operation)
    }

    /**
     * API 31+ makes `setAlarmClock` throw without `USE_EXACT_ALARM` or `SCHEDULE_EXACT_ALARM`, and the app must hold
     * neither (SAT-DT-264-04). The test borrows that one permission from the shell for the call only (measured on the
     * API 36 image: `appops set` does not help, adopting all shell permissions is refused, naming one is accepted).
     */
    private fun setSystemAlarm(epoch: Long) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.adoptShellPermissionIdentity(EXACT_ALARM)
        try {
            alarms.setAlarmClock(AlarmManager.AlarmClockInfo(epoch, operation), operation)
        } finally {
            ui.dropShellPermissionIdentity()
        }
    }

    private fun page(): ShellActivity = rig.show().also { rig.open(it, PageId.TODO) }

    private fun texts(activity: ShellActivity): List<String> =
        rig.onMain {
            val labels = rig.page(activity).all<TextView>().filter { it.isShown }
            labels.map { it.text.toString() }
        }

    private fun rows(
        activity: ShellActivity,
        title: String,
    ): List<TodoRowView> =
        rig.onMain { rig.page(activity).all<TodoRowView>().filter { it.titleView.text.toString() == title } }

    private fun await(
        what: String,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out waiting for: $what", check())
    }

    @Test
    fun the_Next_alarm_row_appears_and_disappears_with_the_system_alarm() {
        assumeTrue("the emulator has an alarm of its own", alarms.nextAlarmClock == null)
        val activity = page()
        val title = rig.target.getString(R.string.app_todo_alarm_title)
        assertTrue("the row is there with no alarm: ${texts(activity)}", title !in texts(activity))
        val soon = LocalDateTime.now().plusHours(3)
        val at = soon.withSecond(0).withNano(0)
        val epoch = at.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        setSystemAlarm(epoch)
        await("the Next alarm row") { title in texts(activity) }
        val shown = texts(activity)
        assertTrue("the alarm time ${HH_MM.format(at)} is not in $shown", HH_MM.format(at) in shown)
        assertTrue(rig.target.getString(R.string.app_todo_alarm_note) in shown)
        alarms.cancel(operation)
        await("the Next alarm row to go") { title !in texts(activity) }
    }

    @Test
    fun the_Home_row_opens_the_page_with_a_real_tap() {
        val activity = rig.show()
        val name = rig.target.getString(R.string.module_todo_name)
        val tiles = rig.onMain { checkNotNull(activity.home).pluginTiles }
        val row = tiles.single { rig.onMain { it.titleView.text.toString() } == name }
        rig.pages.tap(row, row.width / row.resources.displayMetrics.density / 2f)
        rig.settle()
        assertEquals(name, rig.title(activity))
        assertEquals(1, rig.onMain { rig.page(activity).all<KitButton>().count { it.text.toString() == "Add" } })
    }

    @Test
    fun an_added_item_is_a_row_and_deleting_it_removes_it() {
        val activity = page()
        val title = "device-" + System.nanoTime()
        rig.onMain {
            val frame = rig.page(activity)
            frame.all<EditText>().single().setText(title)
            frame.all<KitButton>().single { it.text.toString() == "Add" }.performClick()
        }
        // the typed text is in the field too, so wait for the ROW (a TodoRowView), not for the text
        await("the new row") { rows(activity, title).isNotEmpty() }
        val row = rows(activity, title).single()
        val delete = rig.target.getString(R.string.app_todo_delete)
        rig.onMain {
            val info = row.createAccessibilityNodeInfo()
            val labels = info.actionList.map { "${it.id}:${it.label}" }
            val found = info.actionList.firstOrNull { "${it.label}" == delete }
            val action = checkNotNull(found) { "no '$delete' action in $labels" }
            assertTrue(row.performAccessibilityAction(action.id, null))
        }
        await("the row to go") { rows(activity, title).isEmpty() }
    }

    private companion object {
        const val EXACT_ALARM = "android.permission.USE_EXACT_ALARM"
        val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val WAIT_MS = 15_000L
        const val POLL_MS = 250L
    }
}
