// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Puts the app's notifications ON before a screen opens (T1.383b r10). Home's real hooks (`ShellBannerHooks`) read
 * `NotificationManager.areNotificationsEnabled()` on every tick; when it is false banner 8 ("notifications hidden")
 * fills the slot above the preview and moves every box on Home down 100 dp. Other device tests set the
 * `POST_NOTIFICATION`
 * appop to `ignore` (and reset it afterwards, without waiting for the shell command), so a Home test that ran after
 * one of them could measure another page (REV-383b R4). This is the defence against that dependence, NOT the cause of
 * the red `HomeLiveFeedInstrumentedTest` of run b66b: a probe on the device showed the notifications on and the banner
 * "Hermes link is stopped" (the selector's 5 s gap, see `HomeLiveFeedInstrumentedTest.quiet`). [enable] grants the
 * runtime permission, allows the appop, and fails with a clear message when the platform still reports the
 * notifications off. Nothing is put back: allowed is the state a notification-permitted install has, and the classes
 * that need "off" set and reset it themselves.
 */
class NotificationsOn {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    /** True when the platform reports the app's notifications enabled. */
    fun enabled(): Boolean {
        val manager = target.getSystemService(NotificationManager::class.java)
        return manager?.areNotificationsEnabled() ?: true
    }

    fun enable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permission = Manifest.permission.POST_NOTIFICATIONS
            instrumentation.uiAutomation.grantRuntimePermission(target.packageName, permission)
        }
        shell("cmd appops set ${target.packageName} POST_NOTIFICATION allow")
        val end = System.currentTimeMillis() + WAIT_MS
        while (!enabled() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        check(enabled()) { "the device keeps the notifications of ${target.packageName} off; Home would show banner 8" }
    }

    /** Runs a shell command as the shell user and returns when it has ended (the output is read to the end). */
    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString()
        }

    private companion object {
        const val WAIT_MS = 5_000L
        const val POLL_MS = 100L
    }
}
