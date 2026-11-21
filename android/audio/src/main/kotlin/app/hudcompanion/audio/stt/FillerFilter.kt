// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.audio.stt

/**
 * Removes pure filler words ("э-э", "uh", "euh") from a transcript; [languages] names the tables [words] came from.
 * A table word is a base spelling, and one rule covers its other spellings: every letter may be held (`эм` also
 * matches `эммм`, `euh` also `euhhh`), a word of one repeated part may repeat that part (`э-э` also matches
 * `э-э-э-э`), and the hyphen of a table word also matches U+2010, the non-breaking hyphen, the figure dash, the en and
 * em dash and the minus sign. A word he added may also be a phrase of single spaces with digits, `'` or `’` in it
 * (`как бы`). A filler is a whole word: the characters next to it are not letters, digits, marks,
 * `_`, `'` or `’`, nor a hyphen that joins it to another word, so nothing inside another word is touched. Matching is
 * case-insensitive. A comma, `...`, `…` or a dash right after a filler goes with it; the spaces around it close up; a
 * filler that opened a sentence hands its capital to the next word. A text without a filler comes back unchanged
 * (the same string). A table line ending in ` @unit` marks a filler that is also a unit abbreviation (`мм`): spelled as
 * in the table, it stays when the word before it is a number (`5 мм`, `2,5 мм`, `5-7 мм`), and goes everywhere else
 * (`мм, ну да`, `Ммм... да`). Pure text in, text out: no I/O, no state.
 */
public class FillerFilter(
    words: Collection<String>,
    public val languages: List<String> = emptyList(),
) {
    private val entries: List<Pair<String, Boolean>> =
        words
            .map { it.trim().lowercase() }
            .map { it.removeSuffix(UNIT_MARK).trimEnd() to it.endsWith(UNIT_MARK) }
            .filter { ENTRY.matches(it.first) }
    private val bases: List<String> = entries.map { it.first }.distinct()

    /** The bases that are also a unit abbreviation (`мм`): such a filler stays right after a number. */
    private val unitLike: Set<String> = entries.filter { it.second }.map { it.first }.toSet()

    /** How many distinct table words this filter holds. */
    public val size: Int get() = bases.size

    private val pattern: Regex? =
        bases
            .map(::spelling)
            .distinct()
            .sortedByDescending { it.length } // the dashed spelling of a word before its bare letters
            .takeIf { it.isNotEmpty() }
            ?.let { list -> Regex("$BEFORE(?:${list.joinToString("|")})$AFTER", RegexOption.IGNORE_CASE) }

    /** [text] without its fillers; [text] itself when it has none. */
    public fun clean(text: String): String = cleanCounted(text).first

    /** [text] without its fillers, and how many fillers were taken out (0: [text] itself). */
    public fun cleanCounted(text: String): Pair<String, Int> {
        var current = text
        var removed = 0
        var from = 0
        var hit = pattern?.find(current, from)
        while (hit != null) { // every pass removes a character or moves `from` on, so it ends
            if (keeps(current, hit)) {
                from = hit.range.last + 1
            } else {
                current = remove(current, hit)
                removed++
                from = 0
            }
            hit = pattern?.find(current, from)
        }
        return current to removed
    }

    /** A unit-like filler (`мм`, as spelled in the table) whose previous word is a number is the unit: it stays. */
    private fun keeps(
        text: String,
        hit: MatchResult,
    ): Boolean {
        val at = hit.range.first
        return hit.value.lowercase() in unitLike &&
            at > 0 &&
            text[at - 1].isWhitespace() &&
            NUMBER.matches(text.substring(0, at).trimEnd().takeLastWhile { !it.isWhitespace() })
    }

    private fun remove(
        text: String,
        hit: MatchResult,
    ): String {
        val end = hit.range.last + 1
        val tail = text.substring(end + (TAIL.find(text.substring(end))?.value?.length ?: 0))
        val left = text.substring(0, hit.range.first).trimEnd()
        val word = tail.trimStart()
        val opens = left.isEmpty() || left.last() in SENTENCE_END
        val next = if (opens && hit.value.first().isUpperCase()) word.replaceFirstChar { it.titlecase() } else word
        return when {
            word.isEmpty() -> left.removeSuffix(",")
            word.first() in CLOSING -> left.removeSuffix(",") + next
            left.isEmpty() -> next
            else -> "$left $next"
        }
    }
}

/**
 * The pattern of one table word: each letter may be held; a word of one repeated part may repeat that part; the space
 * of a phrase matches any run of spaces.
 */
private fun spelling(base: String): String {
    val parts = base.split('-').map { part -> part.map(::held).joinToString("") }
    val repeated = parts.size > 1 && parts.distinct().size == 1
    return if (repeated) "${parts[0]}(?:$DASH${parts[0]})+" else parts.joinToString(DASH)
}

/**
 * One character of a table word: a letter held as often as said; a space between the words of a phrase, any run of
 * them; a digit, `'` or `’` as it is.
 */
private fun held(c: Char): String =
    when {
        c == ' ' -> "\\s+"
        c.isLetter() -> "(?:${Regex.escape(c.toString())})+"
        else -> Regex.escape(c.toString())
    }

/**
 * A table word: letters, its parts joined by the ASCII hyphen; a word he added may also hold digits, `'`, `’` and
 * single spaces between its parts (a phrase such as `как бы`).
 */
private val ENTRY = Regex("[\\p{L}\\p{N}'’]+(?:[- ][\\p{L}\\p{N}'’]+)*")

/** A table line that ends with this mark names a filler that is also a unit abbreviation (`мм  @unit`). */
internal const val UNIT_MARK = " @unit"

/** A number as a word of its own: digits with a decimal comma or point, or a range of two (`5`, `2,5`, `5-7`). */
private val NUMBER = Regex("\\p{Nd}+(?:[.,]\\p{Nd}+)?(?:$DASH\\p{Nd}+(?:[.,]\\p{Nd}+)?)?")

/** What counts as part of a word: a filler next to one of these is inside another word and stays. */
private const val WORD_CHARS = "\\p{L}\\p{N}\\p{M}_'’"

/** Hyphens that join two words into one (`um-brella`, `э-то`): a filler joined by one of them stays. */
private const val JOINERS = "\\-\\u2010\\u2011"

/** Every hyphen or dash a transcript may write between the parts of a filler, or right after it. */
private const val DASH = "[\\-\\u2010\\u2011\\u2012\\u2013\\u2014\\u2212]"
private const val BEFORE = "(?<![$WORD_CHARS])(?<![$WORD_CHARS][$JOINERS])"
private const val AFTER = "(?![$WORD_CHARS])(?![$JOINERS][$WORD_CHARS])"

/** What goes with a filler when it follows at once: a comma, three dots, an ellipsis or a dash. */
private val TAIL = Regex("^(?:,|\\.\\.\\.|…|\\s*$DASH)")
private const val SENTENCE_END = ".!?…"
private const val CLOSING = ".!?…;:)"
