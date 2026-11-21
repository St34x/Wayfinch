// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.core.settings

/** A parsed value; [exact] is false when the text was malformed or out of range and [value] is the clamp or default. */
internal class Parsed<T>(
    val value: T,
    val exact: Boolean,
)

/** How one key's value is written as text, read back and kept inside its allowed values. */
internal interface SettingCodec<T> {
    val default: T

    fun parse(text: String): Parsed<T>

    fun format(value: T): String
}

internal class BoolCodec(
    override val default: Boolean,
) : SettingCodec<Boolean> {
    override fun parse(text: String): Parsed<Boolean> =
        when (text) {
            "true" -> Parsed(true, true)
            "false" -> Parsed(false, true)
            else -> Parsed(default, false)
        }

    override fun format(value: Boolean): String = value.toString()
}

/** A closed list of names; anything else is the default. */
internal class ChoiceCodec<T>(
    private val names: Map<String, T>,
    override val default: T,
) : SettingCodec<T> {
    override fun parse(text: String): Parsed<T> =
        if (text in names) Parsed(names.getValue(text), true) else Parsed(default, false)

    override fun format(value: T): String = names.entries.first { it.value == value }.key
}

/** A closed list of numbers (not a range); a number outside it is the default. */
internal class IntChoiceCodec(
    private val allowed: List<Int>,
    override val default: Int,
) : SettingCodec<Int> {
    override fun parse(text: String): Parsed<Int> {
        val number = text.toIntOrNull()
        return if (number != null && number in allowed) Parsed(number, true) else Parsed(default, false)
    }

    override fun format(value: Int): String = value.toString()
}

/** A number in [range]; a number outside it is clamped to the nearer end, text that is no number is the default. */
internal class IntRangeCodec(
    private val range: IntRange,
    override val default: Int,
) : SettingCodec<Int> {
    override fun parse(text: String): Parsed<Int> {
        val number = text.toLongOrNull() ?: return Parsed(default, false)
        val clamped = number.coerceIn(range.first.toLong(), range.last.toLong()).toInt()
        return Parsed(clamped, clamped.toLong() == number)
    }

    override fun format(value: Int): String = value.toString()
}

/** One line of text that matches [pattern] completely (so no control character); anything else is the default. */
internal class TextCodec(
    private val pattern: Regex,
    override val default: String,
) : SettingCodec<String> {
    override fun parse(text: String): Parsed<String> =
        if (pattern.matches(text)) Parsed(text, true) else Parsed(default, false)

    override fun format(value: String): String = value
}
