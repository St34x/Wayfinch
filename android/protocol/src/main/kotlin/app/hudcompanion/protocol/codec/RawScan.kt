// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

internal const val FRAME_CAP = 65_536
internal const val AUDIO_FRAME_CAP = 32_768
private const val MAX_RAW_DEPTH = 35 // envelope 1, body 2, 32 levels of an open object under an array
private const val TYPE_KEY = "\"type\""
private val audioTypes = setOf("audio.chunk", "meeting.audio")

/** The frame cap that applies when the frame's type is one of [types] (the smaller cap wins). */
internal fun capFor(types: Set<String>): Int = if (types.any { it in audioTypes }) AUDIO_FRAME_CAP else FRAME_CAP

/** What the raw text shows before any parser reads it: too deep, and the verbatim top-level `"type"` values. */
internal class RawScan(
    val tooDeep: Boolean,
    val topLevelTypes: Set<String>,
)

/**
 * Counts the open brackets outside strings (stops at the first one over 35) and reads the string after a top-level
 * `"type":` key, the way the server's raw scan does. A `type` written with escapes is not read here; the caller checks
 * the parsed type again.
 */
internal fun scanRaw(text: String): RawScan = Scanner(text).run()

private class Scanner(
    private val text: String,
) {
    private var depth = 0
    private var key = "" // the token before the last one, while both sit at depth 1
    private var last = ""
    private val types = mutableSetOf<String>()

    fun run(): RawScan {
        var at = 0
        while (at < text.length && depth <= MAX_RAW_DEPTH) {
            val end = tokenEnd(at)
            if (end > at) accept(text[at], text.substring(at, end))
            at = maxOf(end, at + 1)
        }
        return RawScan(depth > MAX_RAW_DEPTH, types)
    }

    private fun tokenEnd(at: Int): Int =
        when (text[at]) {
            '"' -> stringEnd(at)
            '[', ']', '{', '}', ':', ',' -> at + 1
            else -> at
        }

    /** The index after the closing quote, or the end of the text for an unterminated string. */
    private fun stringEnd(start: Int): Int {
        var at = start + 1
        while (at < text.length && text[at] != '"') at += if (text[at] == '\\') 2 else 1
        return minOf(at + 1, text.length)
    }

    private fun accept(
        char: Char,
        token: String,
    ) {
        depth = maxOf(depth + depthChange(char), 0)
        val topLevel = depth == 1 && char !in "[]{}"
        if (topLevel && isTypeValue(char)) types.add(token.removeSurrounding("\""))
        key = if (topLevel) last else ""
        last = if (topLevel) token else ""
    }

    private fun depthChange(char: Char): Int =
        when (char) {
            '[', '{' -> 1
            ']', '}' -> -1
            else -> 0
        }

    /** A string right after a top-level `"type":`. */
    private fun isTypeValue(char: Char): Boolean = char == '"' && key == TYPE_KEY && last == ":"
}
