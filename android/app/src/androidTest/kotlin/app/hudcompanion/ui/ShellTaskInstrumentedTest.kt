// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.shell.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SEC T1.382a S-1, decided in T1.382b (task placement of the launcher path): the launcher icon opens the shell in one
 * of the app's own tasks, and the launcher slot started from INSIDE that task (Try again on F6, Continue after
 * enrolment) opens the router and the shell in the same task, not a second one. The other half, a start from another
 * app's task opening a new task, is `StartScreenFlagsTest` (JVM): the test process cannot own a foreign task.
 * Planted negative: a new task on every start -> the second row fails.
 */
class ShellTaskInstrumentedTest {
    private class Enrolled : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = true

        override fun revoked(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val opened = mutableListOf<Activity>()
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        EnrolStarter.testStarter = null
        RouterTestHome.name = null
    }

    private fun shellMonitor() =
        instrumentation.addMonitor(ShellActivity::class.java.name, null, false).also { monitors += it }

    private fun Instrumentation.ActivityMonitor.shell(): Activity =
        checkNotNull(waitForActivityWithTimeout(WAIT_MS)) { "the shell did not open" }.also { opened += it }

    private fun appTaskIds(): List<Int> =
        target.getSystemService(ActivityManager::class.java).appTasks.mapNotNull { it.taskInfo?.taskId }

    /**
     * The launcher icon, as the launcher starts it, on an enrolled phone in the release configuration. Returns once the
     * shell is resumed and the main thread idle: a monitor matches on onResume too, so one added before the first
     * shell's own late onResume would catch that shell instead of a new one (the r2 red "no second shell opened").
     */
    private fun tapIcon(): Activity {
        EnrolStarter.testStarter = Enrolled()
        RouterTestHome.name = ShellActivity::class.java.name
        val monitor = shellMonitor()
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
        target.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        return monitor.shell().also { instrumentation.waitForIdleSync() }
    }

    @Test
    fun theLauncherIconOpensTheShellInOneOfTheAppsOwnTasks() {
        val shell = tapIcon()
        assertTrue("task ${shell.taskId} is not one of the app's ${appTaskIds()}", shell.taskId in appTaskIds())
    }

    @Test
    fun theLauncherSlotStartedInsideTheAppsTaskStaysInThatTask() {
        val first = tapIcon()
        val tasksBefore = appTaskIds().size
        val monitor = shellMonitor()
        instrumentation.runOnMainSync { first.startActivity(Intent(first, MainActivity::class.java)) }
        val second = monitor.shell()
        assertTrue("no second shell opened", second !== first)
        assertEquals("the router left the app's task", first.taskId, second.taskId)
        assertEquals("a second app task appeared", tasksBefore, appTaskIds().size)
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
