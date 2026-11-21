// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

private const val ZWSP = "\u200B"
private const val ELL = "…"

private fun codes(text: String): String = text.map { it.code.toString(16) }.joinToString(" ")

// Samples of the four display languages (the task text: en, fr, ru, uk).
private val samples =
    mapOf(
        "en" to "The quick brown fox jumps over the lazy dog, and the dog sleeps on. Meeting at 14:30 in room 12.",
        "fr" to "Portez ce vieux whisky au juge blond qui fume; où êtes-vous allés ce matin, à l'église ?",
        "ru" to "Съешь ещё этих мягких французских булок, да выпей чаю. Встреча в 14:30 в кабинете номер 12.",
        "uk" to "Чуєш їх, доцю, га? Кумедна ж ти, прощайся без ґольфів! Є ґанок, їжак і щука, та Ґринджоли.",
    )

class TextWidthSpecTest {
    @Test
    fun `widths follow the research anchors for the four languages`() {
        assertEquals(6, GlyphWidths.of(' '.code))
        assertEquals(10, GlyphWidths.of('-'.code))
        assertEquals(12, GlyphWidths.of('а'.code))
        assertEquals(17, GlyphWidths.of('Ж'.code))
        assertEquals(listOf(4, 6, 12, 10, 12, 8), "іїєґҐЇ".map { GlyphWidths.of(it.code) })
        assertEquals(20, GlyphWidths.of('●'.code))
        assertEquals(50, textWidth("hello"))
        assertEquals(30, textWidth("été"))
        assertEquals(64, textWidth("привіт"))
        assertEquals(58, textWidth("ґанок"))
        assertEquals(6 + 6, textWidth("  "))
    }

    @Test
    fun `no glyph of any sample is measured wider than the widest glyph or as the 18 px fallback for uk`() {
        for ((lang, text) in samples) {
            text.codePoints().forEach { cp ->
                val w = GlyphWidths.of(cp)
                assertTrue(w != null && w in 0..GlyphWidths.MAX_PX, "$lang U+${cp.toString(16)} -> $w")
            }
        }
        assertTrue("іїєґҐЇ".all { GlyphWidths.of(it.code) != 18 })
    }

    @Test
    fun `a glyph that is not in the table has no width entry and is measured as the question mark`() {
        assertNull(GlyphWidths.of('★'.code))
        assertNull(GlyphWidths.of(0x1F600))
        assertEquals(textWidth("?"), textWidth("★"))
        assertEquals(textWidth("?"), textWidth("\uD83D")) // a lone surrogate counts as one unknown glyph
    }
}

class FitSpecTest {
    @Test
    fun `fit edge cases`() {
        assertEquals(ZWSP, fit("", 100))
        assertEquals("a", fit("a", 20))
        assertEquals("Ж", fit("Ж", 20))
        assertEquals("●", fit("●", 20))
        assertEquals("aaaa", fit("aaaa", 40)) // exactly at the limit: no cut
        assertEquals("aa$ELL", fit("aaaaa", 40)) // one glyph over: cut, result exactly 40 px
        assertEquals(40, textWidth(fit("aaaaa", 40)))
        assertEquals("aaaaa", fit("aaaaa", 50))
        assertEquals(ELL, fit("abc", 20)) // room for the ellipsis only
        assertEquals("ab", fit("ab", 20))
    }

    @Test
    fun `fit never returns an empty string or a newline`() {
        for (input in listOf("", "\n", "\n\n\n", "\r\n", "\u0000", "\u200B", "😀", "😀😀 😀", "\u202E", "  \n  ")) {
            val row = fit(input, 100)
            assertTrue(row.isNotEmpty(), "empty for ${codes(input)}")
            assertFalse('\n' in row)
        }
        assertEquals(ZWSP, fit("😀😀", 100))
        assertEquals(ZWSP, fit("\n\n", 100))
    }

    @Test
    fun `fit of only spaces is a row of spaces within the width or the empty line glyph`() {
        val row = fit("      ", 100)
        assertTrue(row == ZWSP || row.all { it == ' ' }, row)
        assertTrue(textWidth(row) <= 100)
    }

    @Test
    fun `fit removes emoji and keeps the rest`() {
        assertEquals("ab", fit("a😀b", 100))
        assertEquals("ab", fit("a👨‍👩‍👧b", 100))
        assertEquals("ab", fit("a🇫🇷b", 100))
        assertEquals("a?b", fit("a\uD83Db", 100)) // lone high surrogate
        assertEquals("a?b", fit("a\uDE00b", 100)) // lone low surrogate
        assertEquals("a?b", fit("a\uD835\uDC00b", 100)) // astral letter outside the table: ONE question mark
    }

    @Test
    fun `fit cuts at a code point and never splits a surrogate pair or a composed letter`() {
        val cut = fit("aaé" + "\uD835\uDC00".repeat(5), 70)
        assertTrue(textWidth(cut) <= 70, cut)
        assertTrue(cut.endsWith(ELL))
        assertTrue(cut.none { it.isSurrogate() }, "no surrogate left in $cut")
        assertEquals("é", fit("e\u0301", 100)) // decomposed e + acute is one glyph of the table
        assertEquals("й", fit("и\u0306", 100)) // decomposed Cyrillic short i
        assertEquals("q?", fit("q\u0301", 100)) // no precomposed form: the mark is an unknown glyph
    }

    @Test
    fun `fit joins lines with one space and drops blank lines`() {
        assertEquals("a b", fit("a\nb", 100))
        assertEquals("a b", fit("a\n\n\nb", 100))
        assertEquals("a b", fit("a\r\nb", 100))
        assertEquals("a b", fit("a\rb", 100))
        assertEquals("abc", fit("\nabc\n", 100))
    }

    @Test
    fun `fit of the four samples is inside every width and ends in an ellipsis exactly when it is cut`() {
        for ((lang, text) in samples) {
            for (w in listOf(20, 21, 39, 60, 100, 250, 568, 5000)) {
                val row = fit(text, w)
                assertTrue(textWidth(row) <= w, "$lang $w: ${textWidth(row)}")
                val whole = textWidth(sanitize(text))
                if (whole <= w) assertEquals(sanitize(text), row, "$lang $w uncut") else assertTrue(row.endsWith(ELL))
            }
        }
    }

    @Test
    fun `a width below the widest glyph is refused`() {
        assertThrows(IllegalArgumentException::class.java) { fit("a", 19) }
        assertThrows(IllegalArgumentException::class.java) { fit("a", 0) }
        assertThrows(IllegalArgumentException::class.java) { fit("a", -5) }
    }
}

class WrapSpecTest {
    @Test
    fun `wrap edge cases`() {
        assertEquals(listOf(ZWSP), wrap("", 100, 3))
        assertEquals(listOf(ZWSP), wrap("   ", 100, 3))
        assertEquals(listOf(ZWSP), wrap("\n", 100, 3))
        assertEquals(listOf(ZWSP), wrap("😀", 100, 3))
        assertEquals(listOf("x"), wrap("x", 20, 1))
        assertEquals(listOf("aaaa"), wrap("aaaa", 40, 1)) // exactly at the limit
        assertEquals(listOf("aa$ELL"), wrap("aaaaa", 40, 1)) // one over on the only row
        assertEquals(listOf("aaaa", "a"), wrap("aaaaa", 40, 2))
        assertEquals(listOf("aaaa", "bbbb"), wrap("aaaa bbbb", 40, 2))
        assertEquals(listOf("aaaa", "bb$ELL"), wrap("aaaa bbbbb", 40, 2))
    }

    @Test
    fun `a trailing line break or space adds no row`() {
        assertEquals(listOf("a"), wrap("a\n", 100, 3))
        assertEquals(listOf("a"), wrap("a\n\n\n", 100, 3))
        assertEquals(listOf("a"), wrap("a   ", 100, 3))
        assertEquals(listOf("a", "b"), wrap("a\r\nb\r\n", 100, 3))
    }

    @Test
    fun `line breaks start a row and a blank line is the empty line glyph`() {
        assertEquals(listOf("a", "b"), wrap("a\nb", 200, 3))
        assertEquals(listOf("a", ZWSP, "b"), wrap("a\n\nb", 200, 3))
        // the rest is one cut row: its lines joined by a space
        assertEquals(listOf("a", "b c$ELL"), wrap("a\nb\nc", 200, 2))
    }

    @Test
    fun `text beyond the rows ends its last row in an ellipsis within the width`() {
        for ((lang, text) in samples) {
            val rows = wrap(text, 200, 2)
            assertEquals(2, rows.size, lang)
            assertTrue(rows.last().endsWith(ELL), "$lang ${rows.last()}")
            assertTrue(rows.all { textWidth(it) <= 200 }, lang)
            val roomy = wrap(text, 200, 50)
            assertFalse(roomy.last().endsWith(ELL), lang)
            assertEquals(roomy.take(1), rows.take(1), "the first row does not depend on the row limit ($lang)")
        }
    }

    @Test
    fun `emoji never reach a row`() {
        val rows = wrap("Готово 👍 done ✅ fait 🎉 готово 🇺🇦", 400, 4)
        assertTrue(rows.joinToString("").none { it.isSurrogate() })
        assertEquals("Готовоdonefaitготово", rows.joinToString("").replace(" ", ""))
    }

    @Test
    fun `an argument out of range is refused`() {
        assertThrows(IllegalArgumentException::class.java) { wrap("a", 19, 1) }
        assertThrows(IllegalArgumentException::class.java) { wrap("a", 100, 0) }
        assertThrows(IllegalArgumentException::class.java) { wrap("a", 100, -1) }
    }

    @Test
    fun `random hostile text keeps the row invariants and loses nothing unless it ends in an ellipsis`() {
        val rnd = Random(20261108)
        // table glyphs, spaces, line breaks, emoji and joiners, marks, bidi, astral letters, lone surrogates
        val chars = "abWЖжіїҐé1   \n\n\r\t-.●😀👨\u200D👩\u0301\u200B\u202E𝐀★…?"
        val alphabet = chars.codePoints().toArray().toList() + listOf(0xD83D, 0xDE00)
        repeat(4000) {
            val text = buildString { repeat(rnd.nextInt(0, 60)) { appendCodePoint(alphabet.random(rnd)) } }
            val w = rnd.nextInt(20, 300)
            val lines = rnd.nextInt(1, 6)
            val rows = wrap(text, w, lines)
            val ctx = "text=${codes(text)} w=$w lines=$lines rows=$rows"
            assertTrue(rows.size in 1..lines, ctx)
            for (row in rows) {
                assertTrue(row.isNotEmpty(), ctx)
                assertFalse('\n' in row || '\r' in row, ctx)
                assertTrue(textWidth(row) <= w, ctx)
                assertTrue(row.codePoints().allMatch { GlyphWidths.of(it) != null }, ctx)
            }
            val body = sanitize(text).filter { it != '\n' && it != ' ' && it.toString() != ZWSP }
            val drawn = rows.joinToString("").filter { it != ' ' && it.toString() != ZWSP }
            if (rows.last().endsWith(ELL)) {
                // the kept part is a prefix of the text, or the text itself already held the ellipsis
                assertTrue(body.startsWith(drawn.dropLast(1)), ctx)
            } else {
                assertEquals(body, drawn, ctx)
            }
            assertEquals(rows, wrap(text, w, lines), "deterministic")
        }
    }

    @Test
    fun `a long text is wrapped in bounded time`() {
        val text = "слово ".repeat(40_000) + "Ж".repeat(10_000)
        val t0 = System.nanoTime()
        val rows = wrap(text, 568, 8)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(8, rows.size)
        assertTrue(rows.last().endsWith(ELL))
        assertTrue(ms < 3000, "took $ms ms")
    }
}

class SanitizeSpecTest {
    @Test
    fun `sanitize never returns an empty string or an empty line`() {
        for (input in listOf("", "\n", "\n\n", "a\n\nb", "\n a", "😀", "\u200B", "a\n😀\nb", "\r")) {
            val out = sanitize(input)
            assertTrue(out.isNotEmpty(), input)
            assertTrue(out.split('\n').none { it.isEmpty() }, "empty line in ${codes(out)} for ${codes(input)}")
        }
        assertEquals(ZWSP, sanitize(""))
        assertEquals("a\n$ZWSP\nb", sanitize("a\n\nb"))
    }

    @Test
    fun `sanitize is idempotent and its output holds only table glyphs and newlines`() {
        val rnd = Random(7)
        repeat(3000) {
            val s = String(CharArray(rnd.nextInt(0, 40)) { rnd.nextInt(0, 0x3000).toChar() })
            val once = sanitize(s)
            assertEquals(once, sanitize(once), codes(s))
            assertTrue(once.codePoints().allMatch { it == '\n'.code || GlyphWidths.of(it) != null })
        }
    }

    @Test
    fun `emoji of every family are removed and the text around them stays`() {
        for (e in listOf("😀", "👍🏽", "🎉", "🇺🇦", "👨‍👩‍👧", "✅", "❌", "⭐", "⚡", "🧑‍💻")) {
            assertEquals("ab", sanitize("a${e}b"), codes(e))
        }
        assertEquals("a1b", sanitize("a1️⃣b")) // keycap: the digit stays, selector and keycap mark go
        assertEquals("ab", sanitize("a😀😀😀b"))
        assertEquals("ab", sanitize("a👨‍👩‍👧b"))
    }

    @Test
    fun `unknown glyphs become exactly one question mark each and surrogate pairs are one glyph`() {
        assertEquals("?", sanitize("★"))
        assertEquals("??", sanitize("★☆"))
        assertEquals("?", sanitize("\uD835\uDC00"))
        assertEquals("?", sanitize("\uD83D"))
        assertEquals("a?b", sanitize("a\uDE00b"))
        assertEquals("??", sanitize("日本"))
    }

    @Test
    fun `composed and decomposed forms give the same text`() {
        assertEquals(sanitize("é"), sanitize("e\u0301"))
        assertEquals(sanitize("ё"), sanitize("е\u0308"))
        assertEquals(sanitize("ї"), sanitize("і\u0308"))
        assertEquals("ї", sanitize("і\u0308"))
        assertEquals("й", sanitize("и\u0306"))
    }

    @Test
    fun `controls and invisible characters are removed and line separators normalised`() {
        assertEquals("ab", sanitize("a\u0000b"))
        assertEquals("ab", sanitize("a\u202Eb"))
        assertEquals("ab", sanitize("a\u200Bb"))
        assertEquals("ab", sanitize("a\uFEFFb"))
        assertEquals("a\nb", sanitize("a\r\nb"))
        assertEquals("a\nb", sanitize("a\rb"))
        assertEquals("a b", sanitize("a\tb"))
        assertEquals("a b", sanitize("a\u00A0b"))
    }
}
