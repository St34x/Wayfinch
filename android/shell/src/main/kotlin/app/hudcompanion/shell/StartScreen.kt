// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.os.Process

/**
 * The build's start screen (M45 launch fix, T1.382a): the class named by the string `shell_start_screen`, opened by an
 * explicit in-app intent that carries nothing of the launcher's. The library's value is empty; the app's main source
 * set names its unexported launch router there, so every build (debug, prototype, release) opens the router. A build
 * that names none opens nothing and the launcher icon closes at once (H-25); the launch tests catch that.
 *
 * Task placement (SEC T1.382a S-1, T1.382b): the router and the shell open in the launcher slot's own task only when
 * that task is one of the app's own AND nothing foreign can sit below us in it ([isOwnTask]); otherwise they open in a
 * NEW task, which with the app's empty affinity is the app's own. So another app cannot stack its screens on ours,
 * neither by starting us in its task nor by a `startActivities` batch that puts its activity under our shell.
 */
internal fun Activity.openStartScreen() {
    val screen = getString(R.string.shell_start_screen)
    if (screen.isEmpty()) return
    val appTasks = getSystemService(ActivityManager::class.java).appTasks
    val ids = taskIds(appTasks) { it.taskInfo?.taskId }
    val own = isOwnTask(taskId, ids, isTaskRoot, launchedFromUid == Process.myUid())
    startActivity(Intent().setClassName(this, screen).addFlags(startFlags(own)))
}

/** The flags of the start: none in one of the app's own tasks, a new task in anybody else's (S-1). */
internal fun startFlags(ownTask: Boolean): Int = if (ownTask) 0 else Intent.FLAG_ACTIVITY_NEW_TASK

/**
 * True when this activity's task [taskId] is one of the app's ([appTaskIds], `getAppTasks`: its root activity is ours)
 * and no foreign activity can be below us in it: we are the task root, or an activity of this app started us
 * ([startedByUs]: the launching uid is ours, Try again and Continue). A foreign `startActivities` batch that stacks its
 * activity under us in a task rooted at our launcher slot is neither (S-1-a).
 */
internal fun isOwnTask(
    taskId: Int,
    appTaskIds: List<Int>,
    taskRoot: Boolean,
    startedByUs: Boolean,
): Boolean = taskId in appTaskIds && (taskRoot || startedByUs)

/**
 * The ids of [tasks] ([idOf] null: none); a task that vanished between the list and the call (it throws) is dropped.
 */
internal fun <T> taskIds(
    tasks: List<T>,
    idOf: (T) -> Int?,
): List<Int> = tasks.mapNotNull { runCatching { idOf(it) }.getOrNull() }
