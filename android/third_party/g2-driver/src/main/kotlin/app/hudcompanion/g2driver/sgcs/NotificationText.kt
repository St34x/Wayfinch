// SPDX-License-Identifier: Apache-2.0
// Host shim, not upstream code (see UPSTREAM.md, "Host shims").
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.protocol.codec.splitUtf8

/**
 * One string field of the notification JSON as the firmware takes it: [fit] cleans it ([clean]) and cuts it to the
 * field's byte cap. The caps are the firmware's fixed field buffers, in UTF-8 bytes (strncpy at firmware 0x498a7a, as
 * open-g2-hub `lib/protocol/limits.dart:35-40` records them); they are not limits of ours.
 */
internal object NotificationText {
    const val TITLE_BYTES = 63
    const val SUBTITLE_BYTES = 63
    const val MESSAGE_BYTES = 511
    const val DISPLAY_NAME_BYTES = 31
    const val APP_ID_BYTES = 63

    private const val ELLIPSIS = "…"
    private val ellipsisBytes = ELLIPSIS.toByteArray(Charsets.UTF_8).size

    /**
     * [text] with every C0 and C1 control character and DEL turned into a space (a line feed stays), and the bidi
     * overrides and isolates (U+202A-U+202E, U+2066-U+2069) and the marks U+200E, U+200F and U+061C dropped: they
     * could reorder the text in the firmware list, and a control character costs six bytes once JSON escapes it.
     */
    fun clean(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            when {
                c == '\n' -> out.append(c)
                isControl(c) -> out.append(' ')
                !isBidi(c) -> out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * [clean]ed [text] in at most [maxBytes] UTF-8 bytes: unchanged when it fits, else cut between two code points
     * so that the cut part plus a closing `…` fits.
     */
    fun fit(
        text: String,
        maxBytes: Int,
    ): String {
        val cleaned = clean(text)
        if (cleaned.toByteArray(Charsets.UTF_8).size <= maxBytes) return cleaned
        return splitUtf8(cleaned, maxBytes - ellipsisBytes).first() + ELLIPSIS
    }

    private fun isControl(c: Char): Boolean = c in '\u0000'..'\u001F' || c in '\u007F'..'\u009F'

    private fun isBidi(c: Char): Boolean =
        c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c == '\u200E' || c == '\u200F' || c == '\u061C'
}
