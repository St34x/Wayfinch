// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/** Splits text into UTF-8 chunks of at most N bytes; a cut never falls inside a code point. */
public object Utf8Chunks {
    private const val MIN_CHUNK = 4 // the longest UTF-8 code point
    private const val CONTINUATION_MASK = 0xC0
    private const val CONTINUATION = 0x80

    /** The UTF-8 bytes of [text] in order, each chunk at most [maxBytes] long; an empty text gives no chunk. */
    public fun split(
        text: String,
        maxBytes: Int,
    ): List<ByteArray> {
        require(maxBytes >= MIN_CHUNK) { "maxBytes < $MIN_CHUNK" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        val chunks = ArrayList<ByteArray>()
        var start = 0
        while (start < bytes.size) {
            var end = minOf(start + maxBytes, bytes.size)
            while (end < bytes.size && isContinuation(bytes[end])) end--
            chunks += bytes.copyOfRange(start, end)
            start = end
        }
        return chunks
    }

    /** The last at most [maxBytes] UTF-8 bytes of [text], starting at a code point (the whole text when it fits). */
    public fun tail(
        text: String,
        maxBytes: Int,
    ): ByteArray {
        require(maxBytes >= MIN_CHUNK) { "maxBytes < $MIN_CHUNK" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        var start = maxOf(0, bytes.size - maxBytes)
        while (start < bytes.size && isContinuation(bytes[start])) start++
        return bytes.copyOfRange(start, bytes.size)
    }

    private fun isContinuation(b: Byte): Boolean = (b.toInt() and CONTINUATION_MASK) == CONTINUATION
}
