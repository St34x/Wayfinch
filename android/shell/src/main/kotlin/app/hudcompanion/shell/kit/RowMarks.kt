// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

/** The length of a row mark's lead inside [text]: [lead] characters, never more than the text has, never below 0. */
internal fun markLength(
    text: CharSequence,
    lead: Int,
): Int = lead.coerceIn(0, text.length)

/**
 * A row's summary line with a mark at its start (the `New` word of the agent picker): the first [lead] characters of
 * [text] are bold in `on_surface`, the rest keeps the summary's own `muted` caption look. The mark is a word, never a
 * colour alone, and it is read in place by a screen reader (the span adds no text of its own).
 */
public fun KitStyle.markedLead(
    text: CharSequence,
    lead: Int,
): CharSequence {
    val marked = SpannableString(text)
    val end = markLength(text, lead)
    marked.setSpan(StyleSpan(Typeface.BOLD), 0, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    marked.setSpan(ForegroundColorSpan(onSurface), 0, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
    return marked
}
