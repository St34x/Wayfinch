// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.MsgInBody

/** The most UTF-8 bytes of `msg.in.text` in one frame: the same part size as `msg.out` (protocol/README.md). */
public const val MSG_IN_PART_BYTES: Int = 2048

private const val ONE_BYTE_MAX = 0x7F
private const val TWO_BYTES_MAX = 0x7FF
private const val THREE_BYTES_MAX = 0xFFFF
private const val TWO_BYTES = 2
private const val THREE_BYTES = 3
private const val FOUR_BYTES = 4

/**
 * [text] in consecutive pieces of at most [maxBytes] UTF-8 bytes each, cut only between code points (a surrogate pair
 * stays whole); joined in order they are [text] again. An empty text is one empty piece.
 */
public fun splitUtf8(
    text: String,
    maxBytes: Int = MSG_IN_PART_BYTES,
): List<String> {
    require(maxBytes >= FOUR_BYTES) { "a piece must hold any code point" }
    val pieces = mutableListOf<String>()
    var start = 0
    var used = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val size = utf8Size(cp)
        if (used + size > maxBytes) {
            pieces += text.substring(start, i)
            start = i
            used = 0
        }
        used += size
        i += Character.charCount(cp)
    }
    pieces += text.substring(start)
    return pieces
}

/** UTF-8 bytes of [cp]; a lone surrogate counts 3 (an upper bound: the codec refuses it anyway). */
private fun utf8Size(cp: Int): Int =
    when {
        cp <= ONE_BYTE_MAX -> 1
        cp <= TWO_BYTES_MAX -> TWO_BYTES
        cp <= THREE_BYTES_MAX -> THREE_BYTES
        else -> FOUR_BYTES
    }

/**
 * The `msg.in` bodies of [body]'s text (T1.454: a text of any length). A text of at most [MSG_IN_PART_BYTES] bytes is
 * [body] itself; a longer one is consecutive parts: `part` 0, 1, ..., `partOf` = [firstId] (the envelope id the first
 * part goes out with) on every part after the first, `final` false on every part but the last. `langHint` and `stt`
 * ride on part 0 only (the server writes one audit line per capture); `origin` is on every part (the schema needs it).
 */
public fun msgInParts(
    body: MsgInBody,
    firstId: String,
): List<MsgInBody> {
    val pieces = splitUtf8(body.text)
    if (pieces.size == 1) return listOf(body)
    val last = pieces.lastIndex
    return pieces.mapIndexed { i, piece ->
        val more = if (i < last) false else null
        when (i) {
            0 -> body.copy(text = piece, part = 0L, final = false)
            else -> MsgInBody(piece, body.origin, part = i.toLong(), partOf = firstId, final = more)
        }
    }
}
