// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import app.hudcompanion.enroll.EnrolScreenState

/**
 * T1.345 (operator 2026-11-04): where the one `POST_NOTIFICATIONS` ask is made. First choice: the enrolment success
 * screen, right after the link turned itself on ([askAtEnrolSuccess]). Fallback: the Settings -> Link page, once, when
 * the link is on and the permission is still missing ([askAtSettings], also the path of the first switch-on). A refusal
 * changes nothing: the link runs and Home shows its existing "notification is hidden" line.
 */
internal fun askAtEnrolSuccess(
    shown: EnrolScreenState,
    granted: Boolean,
    askedForThisAttempt: Boolean,
): Boolean = shown is EnrolScreenState.Success && !granted && !askedForThisAttempt

/** The Settings fallback: true (and remembered) at most once, only with the link wanted and the permission missing. */
internal fun askAtSettings(
    wanted: Boolean,
    granted: Boolean,
    store: NotificationAskStore,
): Boolean {
    if (!wanted || granted || store.notificationAsked) return false
    store.notificationAsked = true
    return true
}

/** The "the Settings fallback ask was made" flag as the rule and the tests see it (the real one: [LinkWish]). */
internal interface NotificationAskStore {
    var notificationAsked: Boolean
}

/** The platform side of the ask; tests install a fake in [test] so no system dialog is raised or left behind. */
internal interface NotificationPermission {
    fun granted(context: Context): Boolean

    fun request(
        activity: Activity,
        code: Int,
    )

    companion object {
        @Volatile
        internal var test: NotificationPermission? = null

        fun of(): NotificationPermission = test ?: PlatformNotificationPermission
    }
}

private object PlatformNotificationPermission : NotificationPermission {
    override fun granted(context: Context) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun request(
        activity: Activity,
        code: Int,
    ) = activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), code)
}
