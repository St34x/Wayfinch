// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.view.WindowManager

/**
 * The one place that decides whether a screen of the app may be captured (T1.371 [operator 2026-11-04]). Every
 * `Activity` of the app calls [apply] first in `onCreate`, before `super.onCreate`, so no screen is missed (a source
 * rule test pins it). Default (setting off): `FLAG_SECURE`, as before: no screenshot, no screen recording and a blank
 * recents thumbnail. With the "Allow screenshots" setting on, no screen sets the flag, EXCEPT the enrolment screens
 * ([AlwaysSecure]) and the enrolment dialogs ([secure]): OPEN-S3-3 [operator 2026-11-05] keeps those always secure.
 * The setting is a local preference read when a screen is created and again each time it resumes (SEC I5: turning
 * it off protects a screen already open, and its recents thumbnail, when it comes back to the front); the Settings
 * page re-applies it to itself at once ([refresh]).
 */
public object ScreenCapture {
    private const val FILE = "app_settings"
    private const val KEY = "allow_screenshots"
    private const val SECURE = WindowManager.LayoutParams.FLAG_SECURE

    /** OPEN-S3-3: an enrolment screen; `FLAG_SECURE` whatever the "Allow screenshots" setting says. */
    public interface AlwaysSecure

    /** Whether the user allowed screenshots of the app's screens (false until set). */
    public fun allowed(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    /** Stores the setting; false when it could not be written (the stored value is unchanged). */
    public fun setAllowed(
        context: Context,
        allowed: Boolean,
    ): Boolean = prefs(context).edit().putBoolean(KEY, allowed).commit()

    /**
     * Sets or clears `FLAG_SECURE` on [activity]'s window from the setting and re-applies it at each of its resumes;
     * call it once, before `super.onCreate`.
     */
    public fun apply(activity: Activity) {
        refresh(activity)
        activity.registerActivityLifecycleCallbacks(ResumeRefresh)
    }

    /** Sets or clears `FLAG_SECURE` on [activity]'s window from the stored setting, now; [AlwaysSecure] always sets. */
    public fun refresh(activity: Activity) {
        val window = activity.window
        val open = activity !is AlwaysSecure && allowed(activity)
        if (open) window.clearFlags(SECURE) else window.setFlags(SECURE, SECURE)
    }

    /**
     * OPEN-S3-3: an enrolment dialog's own window is always `FLAG_SECURE` (a dialog is a window of its own: the
     * activity's flag does not reach it). Call it after `create()` and before `show()`; returns [dialog].
     */
    public fun <D : Dialog> secure(dialog: D): D = dialog.also { it.window?.setFlags(SECURE, SECURE) }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
