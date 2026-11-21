// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import android.util.Log
import app.hudcompanion.hermeslink.enroll.LinkLog

/**
 * The app logger (T1.338; 09-log of SAT-PL-09): the one main-source file that names `android.util.Log`. It is the
 * shipped log of the enrolment and link graph (`EnrolEntry`, `LinkEntry`) and writes each port line to Logcat with
 * `Log.i` under the one tag [TAG], in every build type. It takes a `String` only: no throwable, so no stack trace
 * (which carries messages) is ever written. A line is written as [render] gives it. The word table stops unknown
 * sources only; that a line holds no secret is proven by the source pin over its call sites (`LogLinePinTest`).
 */
internal object AppLog : LinkLog {
    /** The one Logcat tag of the app logger. */
    internal const val TAG: String = "HudLink"

    /** What [render] writes in place of a line it does not let through. */
    internal const val UNLISTED: String = "unlisted"

    /** The event words: the first word of a line (the text before its first space) must be one of them. */
    internal val WORDS: Set<String> =
        setOf(
            "enrol",
            "enrol_answer",
            "enrol_marker",
            "enrol_no_answer",
            "enrol_prepare",
            "enrol_result",
            "enrol_send",
            "enrol_sign",
            "enrol_startup",
            "enrol_store",
            "token",
            "trust",
            "identity",
            "revoke",
            "link:",
            "link",
        )

    override fun code(code: String): Unit = write(code)

    override fun line(text: String): Unit = write(text)

    /**
     * [text] unchanged when its first word is in [WORDS] and it holds no character below U+0020 (no `\n` or `\r`, so
     * no forged second Logcat line); every other line, the empty one included, is exactly [UNLISTED].
     */
    internal fun render(text: String): String =
        if (text.substringBefore(' ') in WORDS && text.none { it < ' ' }) text else UNLISTED

    private fun write(text: String) {
        Log.i(TAG, render(text))
    }
}
