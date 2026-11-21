// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.content.Intent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SEC T1.382a S-1, decided in T1.382b and hardened by SEC S-1-a/S-1-b/S-1-c: the launcher slot opens the router in the
 * task it runs in only when that task is one of the app's own AND we are its root or an activity of the app started
 * us; started inside another app's task, or on top of a foreign activity in a task rooted at our launcher slot
 * (`startActivities`), it opens the router in a new task (the app's own, by the empty affinity); a task that vanished
 * while the list was read is not ours. The decision is the pure [isOwnTask]; the device side (launcher path and a start
 * from inside the app's task) is `ShellTaskInstrumentedTest`. A start by another uid cannot be made from the test
 * process: these rows are that case.
 */
class StartScreenFlagsTest {
    private val mine = listOf(7, 9)

    @Test
    fun `in one of the own tasks of the app the start adds no flag`() {
        assertEquals(0, startFlags(ownTask = true))
    }

    @Test
    fun `in the task of another app the start opens a new task`() {
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, startFlags(ownTask = false))
    }

    @Test
    fun `the launcher icon starts us as the root of an own task`() {
        assertTrue(isOwnTask(taskId = 7, appTaskIds = mine, taskRoot = true, startedByUs = false))
    }

    @Test
    fun `an activity of the app that starts us inside its own task keeps that task`() {
        assertTrue(isOwnTask(taskId = 9, appTaskIds = mine, taskRoot = false, startedByUs = true))
    }

    @Test
    fun `another app that starts us in its own task gets a new task`() {
        assertFalse(isOwnTask(taskId = 3, appTaskIds = mine, taskRoot = false, startedByUs = false))
        assertFalse(isOwnTask(taskId = 3, appTaskIds = emptyList(), taskRoot = false, startedByUs = false))
    }

    @Test
    fun `a foreign startActivities batch under our top activity gets a new task`() {
        // [Main + NEW_TASK, foreign, Main]: the task is ours (root = our launcher slot), but we are not its root and
        // the foreign uid started us
        assertFalse(isOwnTask(taskId = 7, appTaskIds = mine, taskRoot = false, startedByUs = false))
    }

    @Test
    fun `being the root of a task that is not ours does not make it ours`() {
        assertFalse(isOwnTask(taskId = 3, appTaskIds = mine, taskRoot = true, startedByUs = true))
    }

    private fun alive(id: Int): Int {
        require(id >= 0) { "task removed" } // what AppTask.getTaskInfo() throws for a task gone from the recents
        return id
    }

    @Test
    fun `a task that vanished while the list was read is left out and its siblings are kept`() {
        assertEquals(mine, taskIds(listOf(7, -1, 9)) { alive(it) })
        assertEquals(emptyList<Int>(), taskIds(listOf(-1)) { alive(it) })
    }

    @Test
    fun `with every task vanished the start opens a new task`() {
        val ids = taskIds(listOf(-1)) { alive(it) }
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK,
            startFlags(isOwnTask(taskId = 7, appTaskIds = ids, taskRoot = true, startedByUs = true)),
        )
    }
}
