// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.Intent
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The launcher slot started INSIDE another app's task (the half of the task-placement rule that the in-app rows
 * cannot reach): the system settings app is in front, the launcher activity is then started into that task (the
 * shell user's `am start --task`, which is what a foreign activity's plain `startActivity` gives). The router and the
 * shell must open in a task of this app, never in the foreign one, where the foreign app's screen would sit under ours.
 * Planted negative: the task is always taken as the app's own -> the shell lands in the foreign task.
 */
class ShellForeignTaskInstrumentedTest {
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

    private val display = DisplayRig()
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
        display.shell("am force-stop $SETTINGS_PACKAGE")
    }

    private fun appTaskIds(): List<Int> =
        target.getSystemService(ActivityManager::class.java).appTasks.mapNotNull { it.taskInfo?.taskId }

    /** The id of the task whose front activity is the system settings app's, waited for. */
    private fun foreignTaskId(): Int {
        val end = System.currentTimeMillis() + WAIT_MS
        while (System.currentTimeMillis() < end) {
            val found = runningTaskOf(SETTINGS_PACKAGE)
            if (found != null) return found
            Thread.sleep(POLL_MS)
        }
        error("the settings app did not come to the front")
    }

    @Suppress("DEPRECATION") // getRunningTasks: the one list that names foreign tasks; the shell identity may read it
    private fun runningTaskOf(pkg: String): Int? {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity()
        try {
            val tasks = target.getSystemService(ActivityManager::class.java).getRunningTasks(RUNNING_TASKS)
            return tasks.firstOrNull { it.topActivity?.packageName == pkg }?.taskId
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test
    fun aLauncherStartInsideAnotherAppsTaskOpensTheShellInATaskOfTheApp() {
        EnrolStarter.testStarter = Enrolled()
        RouterTestHome.name = ShellActivity::class.java.name
        target.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        val foreign = foreignTaskId()
        assertFalse("the settings task is listed as the app's own", foreign in appTaskIds())
        val monitor = instrumentation.addMonitor(ShellActivity::class.java.name, null, false).also { monitors += it }
        val out = display.shell("am start -n ${target.packageName}/$LAUNCHER_SLOT --task $foreign")
        assertFalse("am start was refused: $out", out.contains("Error", ignoreCase = true))
        val shell = checkNotNull(monitor.waitForActivityWithTimeout(WAIT_MS)) { "the shell did not open: $out" }
        opened += shell
        instrumentation.waitForIdleSync()
        assertNotEquals("the shell opened inside the foreign task", foreign, shell.taskId)
        assertTrue("task ${shell.taskId} is not one of the app's ${appTaskIds()}", shell.taskId in appTaskIds())
        assertEquals("the foreign app's front screen changed", foreign, runningTaskOf(SETTINGS_PACKAGE))
    }

    private companion object {
        const val WAIT_MS = 10_000L
        const val POLL_MS = 250L
        const val RUNNING_TASKS = 20
        const val SETTINGS_PACKAGE = "com.android.settings"
        const val LAUNCHER_SLOT = "app.hudcompanion.shell.MainActivity"
    }
}
