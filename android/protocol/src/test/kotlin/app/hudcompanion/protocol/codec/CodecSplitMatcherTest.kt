// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

private const val SEED = 20_261_024L
private const val TEXTS = 60_000
private const val MARGIN = 500

/** The characters and separators of the random texts of one pattern: [clean] ones it may hold, [dirty] more. */
private class Sample(
    val clean: String,
    val cleanSeparators: String,
    val dirty: String,
    val dirtySeparators: String,
)

private val samples =
    mapOf(
        "langTag" to Sample("abAZ09", "-", "abAZ09_\u00e9", "--.-"),
        "skillName" to Sample("abz09_", ".", "abz09_AZ-\u00e9", "..-."),
    )

private fun randomText(
    random: Random,
    alphabet: String,
    separators: String,
): String {
    val builder = StringBuilder()
    repeat(random.nextInt(0, 9)) { index ->
        if (index > 0) builder.append(separators.random(random))
        repeat(random.nextInt(0, 11)) { builder.append(alphabet.random(random)) }
    }
    return builder.toString()
}

/** The matchers that replace the regex loop of a language tag and a skill name keep the schema regex's language. */
class CodecSplitMatcherTest {
    @Test
    fun `the split matchers agree with the schema regexes on random texts of up to eight segments`() {
        val random = Random(SEED)
        for ((name, sample) in samples) {
            val pattern = patterns.getValue(name)
            var accepted = 0
            repeat(TEXTS) {
                val dirty = random.nextInt(4) == 0
                val text =
                    if (dirty) {
                        randomText(random, sample.dirty, sample.dirtySeparators)
                    } else {
                        randomText(random, sample.clean, sample.cleanSeparators)
                    }
                assertEquals(pattern.matchesSchemaRegex(text), pattern.matchesShape(text), "$name '$text'")
                if (pattern.matchesShape(text)) accepted++
            }
            assertTrue(accepted in MARGIN until TEXTS - MARGIN, "$name: $accepted of $TEXTS accepted, one-sided sample")
        }
    }
}
