// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/**
 * The start of an agent reply that fits one glasses pop-up screen. The firmware lists a forwarded notification as a
 * pop-up and draws its own scroll mark when the text is longer than the screen, a mark no gesture can use, so our own
 * reply notification carries only the start (the chat keeps the whole reply). The size is in characters, not bytes:
 * a screen holds characters. Pure.
 */
internal object ReplyOneScreen {
    private const val ELLIPSIS = "…" // the closing mark of the driver's own cut (`NotificationText`)

    /**
     * [text] unchanged when it has at most [maxChars] characters (code points) or [maxChars] is 0 (no cut); else its
     * start cut on the last word boundary inside [maxChars] - 1 characters (inside the window when it holds no
     * space) and closed with `…`, so the result is at most [maxChars] characters.
     */
    fun cut(
        text: String,
        maxChars: Int,
    ): String {
        if (maxChars <= 0 || text.codePointCount(0, text.length) <= maxChars) return text
        val windowEnd = text.offsetByCodePoints(0, maxChars - 1)
        val wordEnd = if (text[windowEnd].isWhitespace()) windowEnd else text.lastSpaceBefore(windowEnd)
        return text.substring(0, if (wordEnd > 0) wordEnd else windowEnd).trimEnd() + ELLIPSIS
    }

    private fun String.lastSpaceBefore(end: Int): Int = substring(0, end).indexOfLast { it.isWhitespace() }
}
