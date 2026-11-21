// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences

/**
 * The in-flight marker of one enrolment attempt (T1.23e): the attempt's key alias (not a secret) in private
 * preferences, written before the request is sent and cleared after the result. Each write is a checked synchronous
 * `commit()`, so a `true` means the value is on disk before the request leaves. [gate] is the run-once and lock of
 * the start-up check over this marker ([EnrolStartupGate.PROCESS] in the app; a test passes one per simulated start).
 */
internal class EnrolMarker(
    private val prefs: SharedPreferences,
    val gate: EnrolStartupGate = EnrolStartupGate.PROCESS,
) {
    fun write(alias: String): Boolean = prefs.edit().putString(KEY, alias).commit()

    fun read(): String? = prefs.getString(KEY, null)

    fun clear(): Boolean = prefs.edit().remove(KEY).commit()

    private companion object {
        const val KEY = "enrol_in_flight_alias"
    }
}
