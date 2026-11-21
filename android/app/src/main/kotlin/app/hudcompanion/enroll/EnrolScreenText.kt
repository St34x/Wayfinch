// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import app.hudcompanion.R
import app.hudcompanion.protocol.enroll.PasteRefusal

/**
 * The input's hint, then (M45) the refusal of the last paste in plain words, so the user can retry. T1.376a RE-1 step
 * 2: an enrolled phone ([reenrol]) gets `app_reenrol_notice` first.
 */
internal fun Activity.inputText(
    refused: String?,
    reenrol: Boolean = false,
): String =
    listOfNotNull(
        if (reenrol) getString(R.string.app_reenrol_notice) else null,
        getString(R.string.app_enrol_hint),
        refused?.let { getString(refusalText(it)) },
    ).joinToString("\n")

/** The fixed sentence for a refusal's name ([PasteRefusal] or the parser's reason); the input text is never shown. */
internal fun refusalText(name: String): Int =
    when (name) {
        PasteRefusal.NO_LINK.name -> R.string.app_enrol_refused_no_link
        PasteRefusal.TWO_LINKS.name -> R.string.app_enrol_refused_two_links
        PasteRefusal.TOO_LARGE.name -> R.string.app_enrol_refused_too_large
        else -> R.string.app_enrol_refused_damaged
    }

/** The waiting text: the fixed line, then the T1.23c fingerprint of the attempt's key once it exists. */
internal fun Activity.waitingText(fingerprint: String?): String =
    listOfNotNull(
        getString(R.string.app_enrol_waiting),
        fingerprint?.let { getString(R.string.app_enrol_key_fingerprint, it) },
    ).joinToString("\n")
