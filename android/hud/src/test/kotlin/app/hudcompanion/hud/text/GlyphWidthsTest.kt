// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Sample sentences for the acceptance rows (ru, uk, en, fr) and the HUD's box widths (inner widths, 576 canvas). */
internal object Samples {
    const val RU = "Съешь же ещё этих мягких французских булок, да выпей чаю. Щётка шьёт жёлтые шляпы юным жителям."
    const val UK = "Чуєш їх, доцю, га? Кумедна ж ти, прощайся без ґольфів! Їжак Ґеорґій їсть щойно спечені яблука."
    const val EN = "The quick brown fox jumps over the lazy dog. Pack my box with five dozen liquor jugs, 0123456789."
    const val FR = "Portez ce vieux whisky au juge blond qui fume, où l'été déjà s'achève. Œuvres d'Æsop: ÇA, Ÿ, ïl."
    val ALL = listOf("ru" to RU, "uk" to UK, "en" to EN, "fr" to FR)

    /** A narrow box, the T1.255 card (34 characters at 9.2 px), the answer page (54), the full inner width. */
    val WIDTHS = listOf(GlyphWidths.MAX_PX, 100, 313, 497, 568)
}

class GlyphWidthsTest {
    private fun width(c: Char): Int? = GlyphWidths.of(c.code)

    @Test
    fun `official anchors from the research table`() {
        assertEquals(6, width(' '))
        assertEquals(10, width('-'))
        assertEquals(12, width('а'))
        assertEquals(15, width('щ'))
        assertEquals(17, width('Ж'))
        assertEquals(GlyphWidths.MAX_PX, width('●'))
    }

    @Test
    fun `ukrainian letters use the official metrics, not the 18 px fallback`() {
        val official = mapOf('і' to 4, 'ї' to 6, 'є' to 12, 'ґ' to 10, 'Ґ' to 12, 'Ї' to 8)
        for ((letter, px) in official) assertEquals(px, width(letter), "width of $letter")
    }

    @Test
    fun `class widths never undershoot the measured averages`() {
        assertTrue(('a'..'z').all { (width(it) ?: 0) >= 10 }, "Latin lower case, average 9.7")
        assertTrue(('A'..'Z').all { (width(it) ?: 0) >= 12 }, "Latin upper case, average 11.5")
        assertTrue(('0'..'9').all { (width(it) ?: 0) >= 12 }, "digits, average 11.3")
        assertTrue(('а'..'я').all { (width(it) ?: 0) >= 12 }, "Cyrillic lower case, average 11.8")
        assertTrue("МШЩЖЮ".all { width(it) == 17 }, "wide Cyrillic capitals, average 16.8")
    }

    @Test
    fun `every letter of the four sample languages is in the table`() {
        for ((lang, sample) in Samples.ALL) {
            val missing = sample.filter { GlyphWidths.of(it.code) == null }
            assertEquals("", missing, "$lang has glyphs outside the table")
        }
    }

    @Test
    fun `the empty line glyph has no width and an unknown glyph is not in the table`() {
        assertEquals(0, GlyphWidths.of(GlyphWidths.EMPTY_LINE.codePointAt(0)))
        assertNull(GlyphWidths.of('✓'.code))
        assertNull(GlyphWidths.of(0x1F600))
        assertNotNull(GlyphWidths.of('…'.code))
    }

    @Test
    fun `textWidth adds the glyph widths and counts an unknown glyph as a question mark`() {
        assertEquals(10 + 6 + 17, textWidth("a Ж"))
        assertEquals(textWidth("?"), textWidth("✓"))
        assertEquals(0, textWidth(""))
    }
}
