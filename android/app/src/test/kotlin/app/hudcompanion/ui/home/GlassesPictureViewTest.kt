// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.ImageBox
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageLayout
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.glasses.page.TextBox
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt
import app.hudcompanion.uitokens.generated.Color as TokenColour

/**
 * T1.418, the phone's glasses preview (`10-phone-screens.md` section 7.2, UX-APP-126): tile pixels at the 576:288
 * aspect (AC-1), the brightness gain on the ink only (AC-2), text kept inside its box and the empty picture (AC-3), and
 * the display-off picture in the `outline` grey on the dark mirror zone `surface_well` (T1.263b r2), one reused pixel
 * buffer per size (review I-3). The contrast of every ink on the zone, both themes: `PreviewContrastTest`.
 */
class GlassesPictureViewTest {
    private val ink = TokenColour.Hud.FG.toInt()
    private val black = TokenColour.Hud.OFF.toInt()
    private val page = TokenColour.PhoneDark.SURFACE_WELL.toInt()
    private val grey = TokenColour.PhoneDark.OUTLINE.toInt()
    private val colours = PreviewColours(page, ink, grey)
    private val sizes = listOf(356 to 178, 304 to 152)

    /** One 200 x 100 tile at (100, 50) whose lit pixels are the block x 40..119, y 20..59 of the tile. */
    private val tileBox = ImageBox("tile", PageRect(100, 50, 200, 100))

    private fun litInTile(
        x: Int,
        y: Int,
    ): Boolean = x in 40..119 && y in 20..59

    private val tilePicture =
        GlassesPicture(
            PageLayout(texts = emptyList(), images = listOf(tileBox)),
            emptyMap(),
            mapOf("tile" to PageImage(200, 100, BooleanArray(200 * 100) { litInTile(it % 200, it / 200) })),
        )

    /** True when view pixel ([px], [py]) at [w] x [h] shows a lit lens pixel of [tilePicture] (nearest lens pixel). */
    private fun expectLit(
        px: Int,
        py: Int,
        w: Int,
        h: Int,
    ): Boolean {
        val lensX = px * 576 / w - 100
        val lensY = py * 288 / h - 50
        return lensX in 0 until 200 && lensY in 0 until 100 && litInTile(lensX, lensY)
    }

    private fun pixels(
        picture: GlassesPicture,
        w: Int,
        h: Int,
        look: PreviewInk,
    ): IntArray = PreviewFrame().fill(picture, w, h, look)

    private fun ch(
        c: Int,
        s: Int,
    ) = (c ushr s) and 0xFF

    private fun blend(
        gain: Float,
        top: Int,
        bottom: Int,
    ): Int {
        val rgb = listOf(16, 8, 0).map { s -> (ch(top, s) * gain + ch(bottom, s) * (1 - gain)).roundToInt() shl s }
        return rgb.fold(0xFF shl 24) { a, b -> a or b }
    }

    /** Asserts every pixel of [out] at [w] x [h] against [expectLit]; returns the number of lit pixels. */
    private fun assertTilePixels(
        out: IntArray,
        w: Int,
        h: Int,
    ): Int {
        var lit = 0
        for (i in out.indices) {
            val want = if (expectLit(i % w, i / w, w, h)) ink else black
            assertEquals(want, out[i], "pixel (${i % w}, ${i / w}) at $w x $h")
            if (want == ink) lit++
        }
        return lit
    }

    @Test
    fun `AC-1 at gain 1 the lit tile pixels have the ink colour and every other pixel is black, at both sizes`() {
        val look = PreviewInk.of(colours.copy(page = black), 1f, true)
        assertEquals(ink, look.lit, "gain 1 on black must be the HUD ink token itself")
        sizes.forEach { (w, h) ->
            assertEquals(576 * h, 288 * w, "aspect 2:1 kept at $w x $h")
            val out = pixels(tilePicture, w, h, look)
            assertEquals(w * h, out.size)
            val lit = assertTilePixels(out, w, h)
            // the lit block is 80 x 40 lens pixels: scaled by w / 576 on both axes (one pixel of rounding per edge)
            val scale = w / 576.0
            val (bw, bh) = (80 * scale) to (40 * scale)
            assertTrue(lit in ((bw - 1) * (bh - 1)).toInt()..((bw + 1) * (bh + 1)).toInt(), "lit $lit at $w x $h")
        }
    }

    @Test
    fun `the unlit pixels take the page colour and an image box without a tile stays unlit`() {
        val look = PreviewInk.of(colours, 1f, true)
        val out = pixels(tilePicture, 356, 178, look)
        assertEquals(page, out[0])
        assertEquals(page, out[out.size - 1])
        val noTile = tilePicture.copy(images = emptyMap())
        assertTrue(pixels(noTile, 356, 178, look).all { it == page })
    }

    @Test
    fun `AC-2 gain 0_6 and 1 scale the ink alpha over the page, gain 0_2 is lifted to 3 to 1, never the page`() {
        val greens = mutableListOf<Int>()
        listOf(0.2f, 0.6f, 1f).forEach { gain ->
            val look = PreviewInk.of(colours, gain, true)
            if (gain > 0.5f) assertEquals(blend(gain, ink, page), look.lit, "ink at gain $gain")
            val ratio = PreviewContrast.ratio(look.lit, page)
            assertTrue(ratio >= PreviewContrast.MIN, "gain $gain: $ratio:1 on the page")
            assertEquals(page, look.unlit, "the page is never scaled (gain $gain)")
            val out = pixels(tilePicture, 304, 152, look)
            assertEquals(look.lit, out[(152 * 85 / 288) * 304 + 304 * 180 / 576], "a lit pixel at gain $gain")
            assertEquals(page, out[0], "an unlit pixel at gain $gain")
            greens += (look.lit ushr 8) and 0xFF
        }
        assertTrue(greens[0] < greens[1] && greens[1] < greens[2], "the ink brightens with the gain: $greens")
        val unlifted = blend(0.2f, ink, page)
        assertTrue(PreviewContrast.ratio(unlifted, page) < PreviewContrast.MIN, "control: gain 0.2 alone is under 3:1")
        assertNotEquals(unlifted, PreviewInk.of(colours, 0.2f, true).lit, "gain 0.2 is lifted to 3:1")
        assertNotEquals(ink, PreviewInk.of(colours, 0.2f, true).lit, "gain 0.2 must not draw the full ink")
    }

    @Test
    fun `a gain or picture change at the same size refills the same buffer, a new size gets a new one`() {
        val frame = PreviewFrame()
        val litAt = (152 * 85 / 288) * 304 + 304 * 180 / 576
        val first = frame.fill(tilePicture, 304, 152, PreviewInk.of(colours, 1f, true))
        val dim = PreviewInk.of(colours, 0.2f, true)
        val second = frame.fill(tilePicture, 304, 152, dim)
        assertTrue(first === second, "a gain change must not allocate a new buffer of the same size")
        assertEquals(dim.lit, second[litAt], "the refilled buffer has the new ink")
        val empty = frame.fill(GlassesPicture.empty(), 304, 152, dim)
        assertTrue(second === empty, "a picture change at the same size reuses the buffer")
        assertTrue(empty.all { it == page }, "no lit pixel of the previous picture is left")
        val resized = frame.fill(tilePicture, 356, 178, dim)
        assertTrue(empty !== resized, "a new size gets a new buffer")
        assertEquals(356 * 178, resized.size)
    }

    @Test
    fun `the gain of a brightness level is 0_2 plus 0_8 x level over 100, clamped`() {
        assertEquals(0.2f, PreviewPixels.gainFor(0), 1e-6f)
        assertEquals(0.6f, PreviewPixels.gainFor(50), 1e-6f)
        assertEquals(1f, PreviewPixels.gainFor(100), 1e-6f)
        assertEquals(1f, PreviewPixels.gainFor(150), 1e-6f)
        assertEquals(0.2f, PreviewPixels.gainFor(-5), 1e-6f)
    }

    @Test
    fun `display off draws the same pixels in the off grey at any gain and never in the ink colour`() {
        listOf(0.2f, 1f).forEach { gain ->
            val off = PreviewInk.of(colours, gain, false)
            assertEquals(grey, off.lit, "display off at gain $gain")
            assertEquals(page, off.unlit)
            val on = pixels(tilePicture, 356, 178, PreviewInk.of(colours, gain, true))
            val dark = pixels(tilePicture, 356, 178, off)
            assertTrue(on.indices.all { (on[it] == page) == (dark[it] == page) }, "the same picture, other colour")
            assertTrue(dark.none { it == PreviewInk.of(colours, gain, true).lit }, "no green pixel while off")
        }
    }

    @Test
    fun `AC-3 a text longer than its box never leaves the box, at both sizes`() {
        val rect = PageRect(10, 20, 200, 62)
        val text = "the quick brown fox jumps over the lazy dog " + "x".repeat(90) + " and on and on and on"
        val picture = GlassesPicture(PageLayout(listOf(TextBox("t", rect))), mapOf("t" to text), emptyMap())
        sizes.forEach { (w, h) ->
            val measure = { s: String -> s.codePointCount(0, s.length) * 9f * h / 288 }
            val lines = PreviewPixels.textLines(picture, w, h, measure)
            val clip = PreviewRect(10 * w / 576, 20 * h / 288, 210 * w / 576, 82 * h / 288)
            val pitch = 27f * h / 288
            assertTrue(lines.isNotEmpty(), "some text shows at $w x $h")
            assertTrue(lines.sumOf { it.text.length } < text.length, "the overflow is dropped at $w x $h")
            lines.forEach { line ->
                assertEquals(clip, line.clip, "clipped to its own box")
                assertTrue(line.x >= clip.left && line.x + measure(line.text) <= clip.right, "width: $line")
                assertTrue(line.top >= clip.top && line.top + pitch <= clip.bottom, "height: $line")
            }
            assertTrue(text.replace(" ", "").startsWith(lines.joinToString("") { it.text.replace(" ", "") }))
        }
    }

    @Test
    fun `wrapping keeps words whole, cuts a too-long word and never splits a code point`() {
        val chars = { s: String -> s.codePointCount(0, s.length).toFloat() }
        assertEquals(listOf("aaa", "bbb"), TextWrap.wrap("aaa bbb", 4f, chars))
        assertEquals(listOf("aaaa", "aaaa", "aa"), TextWrap.wrap("a".repeat(10), 4f, chars))
        assertEquals(listOf("ab", "cd"), TextWrap.wrap("ab\ncd", 9f, chars))
        val emoji = "\uD83D\uDE00"
        assertEquals(listOf(emoji + emoji, emoji), TextWrap.wrap(emoji.repeat(3), 2f, chars))
    }

    @Test
    fun `AC-3 an empty picture paints the unlit colour only and no text`() {
        sizes.forEach { (w, h) ->
            val look = PreviewInk.of(colours.copy(page = black), 1f, true)
            assertTrue(pixels(GlassesPicture.empty(), w, h, look).all { it == black })
            assertTrue(PreviewPixels.textLines(GlassesPicture.empty(), w, h) { it.length.toFloat() }.isEmpty())
        }
        val wall = GlassesPicture.textWall("hello")
        val lines = PreviewPixels.textLines(wall, 356, 178) { it.length.toFloat() }
        assertEquals(listOf("hello"), lines.map { it.text })
        assertEquals(PreviewRect(0, 0, 356, 178), lines.single().clip)
    }

    @Test
    fun `a text box shows at most the lens's 8 lines although more fit the phone`() {
        val tall = GlassesPicture.textWall((1..12).joinToString("\n") { "line $it" })
        val shown = PreviewPixels.textLines(tall, 356, 178) { it.length.toFloat() }.map { it.text }
        assertEquals((1..8).map { "line $it" }, shown, "Hud.Text.LINES caps the lines")
    }
}
