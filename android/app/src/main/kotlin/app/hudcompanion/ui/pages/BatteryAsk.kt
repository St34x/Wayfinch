// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import app.hudcompanion.service.BatteryExemption

/**
 * T1.450 (spec B-23): the battery-optimisation exemption is asked ONCE (the first glasses Connect while the app is not
 * exempt), after a one-line reason; the answer is the user's, the app never asks again by itself. The ask belongs to
 * the screen that owns the Connect action: the link service starts no activity, it only reports the missing
 * exemption ([BatteryExemption]). [decide] is pure.
 */
internal object BatteryAsk {
    private const val PREFS = "glasses_battery_ask"
    private const val ASKED = "asked"

    /** Ask now only when not exempt and never asked before. */
    fun decide(
        exempt: Boolean,
        askedBefore: Boolean,
    ): Boolean = !exempt && !askedBefore

    fun shouldAsk(context: Context): Boolean {
        val exempt = BatteryExemption.granted(context) ?: true
        val asked = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)
        return decide(exempt, asked)
    }

    /** The reason line was shown: never asked again, whatever the answer. */
    fun markAsked(context: Context) {
        context
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(ASKED, true)
            .apply()
    }

    /** Opens the standard system dialog for this package, from the screen (an Activity context). */
    @SuppressLint("BatteryLife") // the exemption keeps a companion-device link alive; asked once, with a reason
    fun open(context: Context) {
        val intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // a phone without the screen: nothing to ask
        }
    }
}
