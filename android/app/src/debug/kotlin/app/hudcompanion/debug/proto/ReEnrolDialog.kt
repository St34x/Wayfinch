// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.view.MotionEvent
import android.widget.Button
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.uitokens.generated.Size

/**
 * PS-52 (T1.376b R3-6, `10-phone-screens.md` section 11): "Enrol this phone again?" with Cancel and Continue. Cancel
 * closes it and changes nothing. Continue opens the enrolment screen's paste input by an explicit `Intent` with no
 * data and no extra: the screen takes its re-enrol mode from the stored identity (T1.376a, SEC-SPEC-07), a pasted code
 * still goes through its host confirm, and the current identity and link keep working until a new enrolment succeeds.
 * Continue drops a touch whose window was fully or partly covered by another window (SEC-SPEC-24, DS 4.3), as the
 * enrolment screen's buttons do. Like the RE-1 dialog of the Settings page (T1.376a) its window is always
 * `FLAG_SECURE` (OPEN-S3-3). Nothing is read, written or stopped here.
 */
internal object ReEnrolDialog {
    fun show(screen: Activity): AlertDialog {
        val dialog =
            AlertDialog
                .Builder(screen)
                .setTitle(R.string.app_dialog_reenrol_title)
                .setMessage(R.string.app_dialog_reenrol_body)
                .setNegativeButton(R.string.app_action_cancel, null)
                .setPositiveButton(R.string.app_action_continue, null)
                .create()
        dialog.setOnShowListener {
            val min = (Size.Phone.TOUCH_MIN_DP * screen.resources.displayMetrics.density).toInt()
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.minimumHeight = min
            dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.let { go ->
                go.minimumHeight = min
                dropObscuredTouches(go)
                go.setOnClickListener {
                    dialog.dismiss()
                    screen.startActivity(Intent(screen, EnrollActivity::class.java))
                }
            }
        }
        // OPEN-S3-3: a dialog of the enrolment path is always FLAG_SECURE (its own window), as T1.376a's RE-1 dialog
        ScreenCapture.secure(dialog).show()
        return dialog
    }

    @SuppressLint("ClickableViewAccessibility") // reason: drops covered touches only; a plain tap still clicks
    private fun dropObscuredTouches(button: Button) {
        button.filterTouchesWhenObscured = true
        button.setOnTouchListener { _, event -> event.flags and OBSCURED != 0 }
    }

    private const val OBSCURED = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
}
