// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The composer's height rule of the composer-expand UX spec, sections 3 and 4, as numbers: the spec's own table of
 * the reference phone (412 x 915 dp, keyboard up: 519 dp between the app bar and the keyboard; keyboard down: 731 dp)
 * and the small phone (360 x 740 dp: 362 dp). `above` = what the block holds besides the text region: the agent chip
 * band (48 dp), the pinned rows (quote 56 dp, files 48 dp) and the 8 dp gap under the field.
 */
class ComposerCapTest {
    private val line = 24
    private val gap = 8
    private val band = 48
    private val pinned = 104

    @Suppress("LongParameterList") // a test helper with the columns of the spec's table, one call per row
    private fun region(
        lines: Int,
        share: Int,
        room: Int,
        above: Int,
        lineDp: Int = line,
    ): Int? = ComposerCap.capDp(lines to share, room, above, lineDp)

    @Test
    fun `the spec's identities are token sums`() {
        assertEquals(3, ComposerCap.FLOOR_LINES)
        assertEquals(108, ComposerCap.GLYPH_REGION_MIN_DP, "48 + 8 + 56 - 4")
        assertEquals(32, ComposerCap.VERTICAL_DP, "lines x 24 + 32")
    }

    @Test
    fun `six lines hold 176 dp on the reference phone with one agent`() {
        assertEquals(176, region(6, 50, 519, gap))
    }

    @Test
    fun `the list keeps 335 dp, 65 percent of the 519 dp`() {
        val field = checkNotNull(region(6, 50, 519, gap))
        assertEquals(335, 519 - field - gap)
    }

    @Test
    fun `the cap is N lines for 3 to 12, values of 1 and 2 are raised to 3`() {
        (3..12).forEach { n ->
            val want = maxOf(n * line + ComposerCap.VERTICAL_DP, ComposerCap.GLYPH_REGION_MIN_DP)
            assertEquals(want, region(n, 0, 519, gap), "N = $n, no share rule")
        }
        assertEquals(region(3, 0, 519, gap), region(1, 0, 519, gap))
        assertEquals(region(3, 0, 519, gap), region(2, 0, 519, gap))
    }

    @Test
    fun `lines 0 is no line cap and both 0 is no cap at all`() {
        assertEquals(null, region(0, 0, 519, gap))
        assertTrue(checkNotNull(region(0, 50, 519, gap)) > 176, "the share rule alone: 9 lines")
        assertEquals(9 * line + ComposerCap.VERTICAL_DP, region(0, 50, 519, gap))
    }

    @Test
    fun `the small phone holds 5 lines with one agent and 3 with three agents`() {
        assertEquals(152, region(6, 50, 362, gap))
        assertEquals(362 - 152 - gap, 202)
        val three = checkNotNull(region(6, 50, 362, gap + band))
        assertEquals(108, three)
        assertEquals(198, 362 - three - gap - band)
    }

    @Test
    fun `the floor wins over the share, with the pinned rows on top`() {
        // reference phone, 3 agents + quote + files: the share leaves 2 lines, the floor shows 3 (text region 108)
        val text = checkNotNull(region(6, 50, 519, gap + band + pinned))
        assertEquals(108, text)
        assertEquals(212, pinned + text, "the field is 104 + 108")
        assertEquals(251, 519 - 212 - gap - band, "the list")
    }

    @Test
    fun `the share of 30 40 50 60 70 holds for the block, floor excepted`() {
        listOf(30, 40, 50, 60, 70).forEach { share ->
            val text = checkNotNull(region(0, share, 731, gap + band))
            val block = text + gap + band
            assertTrue(block <= 731 * share / 100, "share $share: block $block")
            assertTrue(block > 731 * share / 100 - line, "share $share: the block is the largest that fits")
        }
    }

    @Test
    fun `keyboard down on the reference phone the cap is still 6 lines`() {
        assertEquals(176, region(6, 50, 731, gap))
        assertEquals(176, region(6, 50, 731, gap + band))
    }

    @Test
    fun `at 200 percent the cap is 4 lines of 48 dp, 224 dp, the list 287 dp`() {
        val text = region(6, 50, 519, gap, lineDp = 48)
        assertEquals(224, text)
        assertEquals(287, 519 - checkNotNull(text) - gap)
    }

    @Test
    fun `the glyph shows exactly while the text is taller than the capped region`() {
        assertTrue(ComposerCap.glyphShows(true, 177, 176))
        assertFalse(ComposerCap.glyphShows(true, 176, 176))
        assertFalse(ComposerCap.glyphShows(true, 56, 176))
        assertFalse(ComposerCap.glyphShows(true, 5_000, null), "no cap: nothing hides")
    }

    @Test
    fun `expand off shows no glyph however tall the text is`() {
        assertFalse(ComposerCap.glyphShows(false, 5_000, 176))
        assertNull(region(0, 0, 519, gap))
    }

    @Test
    fun `with the glyph the text region is at least 108 dp, glyph and Send 8 dp apart`() {
        val send = 4 // the Send target's inset inside the 56 dp row
        val smallest = checkNotNull(region(3, 30, 300, gap + band + pinned))
        assertEquals(108, smallest)
        val glyphTarget = 48
        assertEquals(8, (smallest - 56 + send) - glyphTarget, "the Send target starts 8 dp below the glyph target")
    }
}
