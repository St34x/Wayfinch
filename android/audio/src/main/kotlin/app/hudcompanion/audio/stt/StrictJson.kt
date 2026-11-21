// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

private const val MALFORMED = "malformed JSON"
private const val HEX = 16
private const val HEX_DIGITS = 4
private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
private val SIMPLE_ESCAPES =
    mapOf('"' to '"', '\\' to '\\', '/' to '/', 'b' to '\b', 'f' to '\u000C', 'n' to '\n', 'r' to '\r', 't' to '\t')

/** A strict reader for provider frames: one value, bounded depth, fixed error text (never any of the input). */
internal object StrictJson {
    /** Map, List, String, Double, Boolean or null; anything else in the text throws [IllegalArgumentException]. */
    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.end()
        return value
    }
}

private class Reader(
    private val s: String,
) {
    private var i = 0

    fun end() = require(!hasMore()) { MALFORMED }

    fun value(depth: Int): Any? {
        require(hasMore()) { MALFORMED }
        return when (s[i]) {
            '{' -> obj(depth + 1)
            '[' -> arr(depth + 1)
            '"' -> str(1)
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> num()
        }
    }

    private fun obj(depth: Int): Map<String, Any?> {
        require(depth <= SonioxFields.MAX_JSON_DEPTH) { MALFORMED }
        i++
        val map = LinkedHashMap<String, Any?>()
        if (take('}')) return map
        do {
            require(take('"')) { MALFORMED }
            val key = str(0)
            require(take(':')) { MALFORMED }
            map[key] = value(depth)
        } while (take(','))
        require(take('}')) { MALFORMED }
        return map
    }

    private fun arr(depth: Int): List<Any?> {
        require(depth <= SonioxFields.MAX_JSON_DEPTH) { MALFORMED }
        i++
        val list = ArrayList<Any?>()
        if (take(']')) return list
        do {
            list.add(value(depth))
        } while (take(','))
        require(take(']')) { MALFORMED }
        return list
    }

    private fun str(skip: Int): String {
        i += skip
        val out = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            require(c >= ' ') { MALFORMED }
            when (c) {
                '"' -> return out.toString()
                '\\' -> out.append(escape())
                else -> out.append(c)
            }
        }
        throw IllegalArgumentException(MALFORMED)
    }

    private fun escape(): Char {
        require(i < s.length) { MALFORMED }
        val e = s[i++]
        if (e != 'u') return SIMPLE_ESCAPES[e] ?: throw IllegalArgumentException(MALFORMED)
        require(i + HEX_DIGITS <= s.length) { MALFORMED }
        val digits = s.substring(i, i + HEX_DIGITS)
        require(digits.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { MALFORMED }
        i += HEX_DIGITS
        return digits.toInt(HEX).toChar()
    }

    private fun num(): Double {
        val match = requireNotNull(NUMBER.matchAt(s, i)) { MALFORMED }
        i += match.value.length
        return match.value.toDouble()
    }

    private fun literal(
        word: String,
        value: Any?,
    ): Any? {
        require(s.startsWith(word, i)) { MALFORMED }
        i += word.length
        return value
    }

    private fun take(c: Char): Boolean {
        val hit = hasMore() && s[i] == c
        if (hit) i++
        return hit
    }

    private fun hasMore(): Boolean {
        while (i < s.length && s[i] in " \t\r\n") i++
        return i < s.length
    }
}
