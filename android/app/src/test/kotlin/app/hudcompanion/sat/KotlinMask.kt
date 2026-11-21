// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

/**
 * [source] with every comment and the text of every literal replaced by spaces. Offsets and line breaks stay, so a
 * match in the result points at the same place in the original. What stays is code: the quotes that open and close a
 * string, and the expressions of `${...}` templates, which are code inside a string.
 *
 * It is a lexer, not a regex pass: a comment opener inside a string is text, a `"` inside a comment or a character
 * literal is not a string, block comments nest, a raw string closes on a run of three or more quotes (the last three
 * close it), backtick names are names, and in a `$$"..."` literal (Kotlin 2.2) only `$${` opens a template.
 */
internal fun maskKotlin(source: String): String = KotlinMasker(source).mask()

/** +1 for an opening brace, -1 for a closing one, else 0. */
internal fun braceDelta(c: Char): Int =
    when (c) {
        '{' -> 1
        '}' -> -1
        else -> 0
    }

private class KotlinMasker(
    private val src: String,
) {
    private val out = CharArray(src.length) { if (src[it] == '\n' || src[it] == '\r') src[it] else ' ' }
    private var i = 0

    fun mask(): String {
        code(inTemplate = false)
        return String(out)
    }

    /** Copies [count] characters of code to the result. */
    private fun keep(count: Int = 1) {
        src.toCharArray(out, i, i, i + count)
        i += count
    }

    /** Code up to the end of the text, or (in a template) up to the `}` that closes the `${`. */
    private fun code(inTemplate: Boolean) {
        var depth = 0
        while (i < src.length && !closesTemplate(inTemplate, depth)) {
            if (!skipNonCode()) {
                depth += braceDelta(src[i])
                keep()
            }
        }
        if (inTemplate) i++ // the `}` that closes the template (or the end of the text)
    }

    private fun closesTemplate(
        inTemplate: Boolean,
        depth: Int,
    ): Boolean = inTemplate && depth == 0 && src[i] == '}'

    /** Consumes a comment or literal that starts at [i]; false when the character there is plain code. */
    private fun skipNonCode(): Boolean {
        when {
            src.startsWith("//", i) -> lineComment()
            src.startsWith("/*", i) -> blockComment()
            src[i] == '"' -> stringLiteral()
            src[i] == '\'' -> quoted(CHAR)
            src[i] == '`' -> quoted(BACKTICK)
            else -> return false
        }
        return true
    }

    private fun lineComment() {
        while (i < src.length && src[i] != '\n') i++
    }

    private fun blockComment() {
        var depth = 0
        do {
            val delta = commentDelta()
            depth += delta
            i += if (delta == 0) 1 else 2
        } while (depth > 0 && i < src.length)
    }

    /** +1 at a comment opener, -1 at a closer, else 0. */
    private fun commentDelta(): Int =
        when {
            src.startsWith("/*", i) -> 1
            src.startsWith("*/", i) -> -1
            else -> 0
        }

    /** A character literal or a backtick name is blanked as a whole; a lone quote or backtick stays code. */
    private fun quoted(pattern: Regex) {
        val match = pattern.matchAt(src, i)
        if (match == null) keep() else i += match.value.length
    }

    private fun stringLiteral() {
        val dollars = maxOf(1, (1..i).takeWhile { src[i - it] == '$' }.size)
        val raw = src.startsWith("\"\"\"", i)
        keep(if (raw) 3 else 1)
        var open = true
        while (open && i < src.length) open = if (raw) rawStep(dollars) else plainStep(dollars)
    }

    /** One step inside `"..."`; false once the literal is closed or broken off at the end of the line. */
    private fun plainStep(dollars: Int): Boolean {
        val c = src[i]
        when (c) {
            '"' -> keep()
            '\\' -> i = minOf(i + 2, src.length)
            '$' -> template(dollars)
            else -> i++
        }
        return c != '"' && c != '\n'
    }

    /** One step inside `"""..."""`; false once a run of three or more quotes has closed it. */
    private fun rawStep(dollars: Int): Boolean {
        val quotes = (i until src.length).takeWhile { src[it] == '"' }.size
        when {
            quotes >= 3 -> closeRaw(quotes)
            quotes > 0 -> i += quotes
            src[i] == '$' -> template(dollars)
            else -> i++
        }
        return quotes < 3
    }

    private fun closeRaw(quotes: Int) {
        i += quotes - 3
        keep(3)
    }

    /** A `$` in a literal: [dollars] of them in a row and a `{` open a template (code); anything else is text. */
    private fun template(dollars: Int) {
        val run = (i until src.length).takeWhile { src[it] == '$' }.size
        if (run >= dollars && src.startsWith("{", i + run)) {
            i += run + 1
            code(inTemplate = true)
        } else {
            i += run
        }
    }

    private companion object {
        val CHAR = Regex("""'(?:\\u[0-9a-fA-F]{4}|\\.|[^'\\\n])'""")
        val BACKTICK = Regex("""`[^`\n]*`""")
    }
}
