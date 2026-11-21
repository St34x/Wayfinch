// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.shell.MainActivity
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.fitSystemBars
import app.hudcompanion.uitokens.generated.Space

/**
 * PS-17 F6 "Secure storage not available" (T1.382a, E104): the launch router could not read the enrolment stores. It is
 * not the paste input: an enrolled phone must not look unenrolled. "Try again" runs the router again, "Close" leaves
 * the app. Not exported, no intent filter; it reads nothing it was started with and shows fixed texts only (no
 * exception message). T1.388a moves the layout into the enrolment kit.
 */
class StorageErrorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        val pad = (Space.Phone.M_DP * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.setPadding(pad, pad, pad, pad)
        val title = TextView(this).apply { setText(R.string.app_enrol_storage_title) }
        title.setTypeface(title.typeface, Typeface.BOLD)
        val body = TextView(this).apply { setText(R.string.app_enrol_storage_error) }
        val retry = Button(this).apply { setText(R.string.app_enrol_try_again) }
        retry.setOnClickListener { tryAgain() }
        val close = Button(this).apply { setText(R.string.app_enrol_close) }
        close.setOnClickListener { finish() }
        listOf(title, body, retry, close).forEach {
            column.addView(
                it,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        setContentView(column.fitSystemBars())
    }

    /** The launcher slot starts the router again; this screen closes so Back does not return to it. */
    private fun tryAgain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
