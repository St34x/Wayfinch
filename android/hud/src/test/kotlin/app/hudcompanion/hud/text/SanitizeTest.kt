// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hud.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SanitizeTest {
    private val empty = GlyphWidths.EMPTY_LINE

    @Test
    fun `text of the four languages passes unchanged`() {
        for ((lang, sample) in Samples.ALL) assertEquals(sample, sanitize(sample), lang)
    }

    @Test
    fun `emoji are removed with their joiners, selectors and skin tones`() {
        assertEquals("ok ", sanitize("ok 😀"))
        assertEquals("a b", sanitize("a 👍🏽b"))
        assertEquals("flag: ", sanitize("flag: 🇫🇷"))
        assertEquals("fam", sanitize("f👨\u200D👩\u200D👧am"))
        assertEquals("done ", sanitize("done ✅"))
        assertEquals("x", sanitize("x\uFE0F"))
    }

    @Test
    fun `characters of the dingbat kind and other unknown glyphs become a question mark`() {
        assertEquals("? ? ? ?", sanitize("✓ ⚠ ❚ ×"))
        assertEquals("a?b", sanitize("a漢b"))
        assertEquals("?", sanitize("\uD800"))
    }

    @Test
    fun `controls, bidi marks and zero-width characters are removed`() {
        assertEquals("ab", sanitize("a\u0000\u0007\u001Bb"))
        assertEquals("ab", sanitize("a\u202Eb"))
        assertEquals("ab", sanitize("\u200Fa\u2066b\u2069"))
        assertEquals("ab", sanitize("a\u200Bb\u200C\u2060\uFEFF"))
        assertEquals("ab", sanitize("a\u00ADb"))
    }

    @Test
    fun `line breaks are normalised and tabs become spaces`() {
        assertEquals("a\nb\nc", sanitize("a\r\nb\rc"))
        assertEquals("a b", sanitize("a\tb"))
    }

    @Test
    fun `an empty line is never empty`() {
        assertEquals(empty, sanitize(""))
        assertEquals(empty, sanitize("😀"))
        assertEquals("a\n$empty\nb", sanitize("a\n\nb"))
        assertEquals("a\n$empty", sanitize("a\n"))
        assertTrue(sanitize("\n\n").split('\n').none { it.isEmpty() })
    }

    @Test
    fun `decomposed letters are composed and typographic marks get ASCII stand-ins`() {
        assertEquals("é ї й", sanitize("e\u0301 і\u0308 и\u0306"))
        assertEquals("l'été \"x\" \"y\" a-b-c", sanitize("l’été “x” «y» a–b—c"))
        assertEquals("a b", sanitize("a\u00A0b"))
    }

    @Test
    fun `sanitized text only holds glyphs of the table and line breaks`() {
        val hostile = "x😀✓\u202E漢\r\n\u0000" + Samples.RU + "🇫🇷\uD800"
        assertTrue(sanitize(hostile).all { it == '\n' || GlyphWidths.of(it.code) != null })
    }

    @Test
    fun `a box narrower than the widest glyph is refused`() {
        assertThrows(IllegalArgumentException::class.java) { fit("a", GlyphWidths.MAX_PX - 1) }
        assertThrows(IllegalArgumentException::class.java) { wrap("a", GlyphWidths.MAX_PX - 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { wrap("a", GlyphWidths.MAX_PX, 0) }
    }
}
