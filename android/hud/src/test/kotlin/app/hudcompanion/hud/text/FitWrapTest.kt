// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FitTest {
    @Test
    fun `a row that fits is returned as it is`() {
        assertEquals("aaaa", fit("aaaa", 40))
        assertEquals("Привіт", fit("Привіт", Samples.WIDTHS.last()))
    }

    @Test
    fun `a row one pixel too wide ends in an ellipsis within the width`() {
        assertEquals("a…", fit("aaaa", 39))
        assertEquals("aa…", fit("aaaaa", 40))
        assertEquals(40, textWidth(fit("aaaaa", 40)))
    }

    @Test
    fun `the cut never leaves a space before the ellipsis`() {
        assertEquals("aaa b…", fit("aaa bbb ccc", 70))
        assertEquals("aaa…", fit("aaa  bbb", 52))
    }

    @Test
    fun `no row of the four languages exceeds the width`() {
        for ((lang, sample) in Samples.ALL) {
            for (width in Samples.WIDTHS) {
                val row = fit(sample, width)
                assertTrue(textWidth(row) <= width, "$lang at $width: ${textWidth(row)} px")
                assertEquals(textWidth(sample) > width, row.endsWith(GlyphWidths.ELLIPSIS), "$lang at $width")
            }
        }
    }

    @Test
    fun `a row longer than the card ends in an ellipsis and keeps as much as fits`() {
        val row = fit(Samples.UK, 313)
        assertTrue(row.endsWith(GlyphWidths.ELLIPSIS))
        assertTrue(Samples.UK.startsWith(row.dropLast(1)))
        assertTrue(textWidth(row) > 313 - 17 - 6, "the cut keeps all that fits: ${textWidth(row)} px")
    }

    @Test
    fun `line breaks collapse to spaces and the input is sanitized first`() {
        assertEquals("a b c", fit("a\nb\n\nc", 568))
        assertEquals("ok ?", fit("ok 😀✓", 568))
        assertEquals(GlyphWidths.EMPTY_LINE, fit("", 568))
    }
}

class WrapTest {
    @Test
    fun `rows break at spaces and fill the width`() {
        assertEquals(listOf("aaa bbb", "ccc"), wrap("aaa bbb ccc", 70, 3))
        assertEquals(listOf("aaa", "bbb", "ccc"), wrap("aaa bbb ccc", 65, 3))
    }

    @Test
    fun `a space that does not fit ends the row instead of moving the word`() {
        assertEquals(listOf("aaaa", "bbbb"), wrap("aaaa bbbb", 40, 2))
    }

    @Test
    fun `no row of the four languages exceeds the width and nothing is lost`() {
        for ((lang, sample) in Samples.ALL) {
            for (width in Samples.WIDTHS) {
                val rows = wrap(sample, width, 1000)
                assertTrue(rows.all { textWidth(it) <= width }, "$lang at $width")
                assertFalse(rows.any { it.endsWith(GlyphWidths.ELLIPSIS) }, "$lang at $width: nothing was cut")
                assertEquals(sample.replace(" ", ""), rows.joinToString("").replace(" ", ""), "$lang at $width")
            }
        }
    }

    @Test
    fun `text beyond the allowed rows ends its last row with an ellipsis`() {
        assertEquals(listOf("aaa b…"), wrap("aaa bbb ccc", 70, 1))
        for ((lang, sample) in Samples.ALL) {
            val rows = wrap(sample, 313, 2)
            assertEquals(2, rows.size, lang)
            assertTrue(rows.last().endsWith(GlyphWidths.ELLIPSIS), lang)
            assertTrue(rows.all { textWidth(it) <= 313 }, lang)
            assertFalse(rows.first().endsWith(GlyphWidths.ELLIPSIS), lang)
        }
    }

    @Test
    fun `text that fills the rows exactly is not cut`() {
        assertEquals(listOf("aaa bbb", "ccc"), wrap("aaa bbb ccc", 70, 2))
    }

    @Test
    fun `a word wider than the box is broken inside the word`() {
        val rows = wrap("a".repeat(25), 100, 5)
        assertEquals(listOf("a".repeat(10), "a".repeat(10), "a".repeat(5)), rows)
        assertEquals(listOf("abcde", "fghij"), wrap("abcdefghij", 50, 5))
    }

    @Test
    fun `line breaks start a row and an empty line stays one`() {
        assertEquals(listOf("a", GlyphWidths.EMPTY_LINE, "b"), wrap("a\n\nb", 568, 5))
        assertEquals(listOf("a"), wrap("a\n\n", 568, 5))
        assertEquals(listOf(GlyphWidths.EMPTY_LINE), wrap("", 568, 5))
        assertEquals(listOf(GlyphWidths.EMPTY_LINE), wrap("😀", 568, 5))
    }

    @Test
    fun `hostile text and every width give rows inside the box`() {
        val hostile = "\u202E😀✓ " + Samples.RU.repeat(3) + "\n\n" + "Ж".repeat(40) + " \uD800 " + Samples.FR
        for (width in GlyphWidths.MAX_PX..Samples.WIDTHS.last() step 13) {
            for (lines in listOf(1, 2, 8)) {
                val rows = wrap(hostile, width, lines)
                assertTrue(rows.size in 1..lines, "rows at $width/$lines: ${rows.size}")
                assertTrue(rows.all { it.isNotEmpty() && textWidth(it) <= width }, "$width/$lines")
            }
        }
    }
}
