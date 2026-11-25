// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * T1.422: the kit's pixel icon set ([PixelGlyphs], generated) is the design json cell for cell, in both forms, for
 * every glyph (the json is the test resource the generator reads, a byte copy of the approved design file of the
 * target mockups of 2026-11-05). One flipped cell in the data turns a row red.
 */
class PixelGlyphsTest {
    private class Icon(
        val name: String,
        val n: Int,
        val off: List<String>,
        val on: List<String>,
    )

    private val text =
        checkNotNull(javaClass.getResourceAsStream("/glyphs_pixel_v6.json")) { "no json" }.reader().readText()

    private fun rowsOf(list: String) = ROW.findAll(list).map { it.groupValues[1] }.toList()

    /** The icons of the json in its order (a small reader of its fixed layout; android's org.json is a stub here). */
    private val icons: List<Icon> =
        ICON
            .findAll(text)
            .map { m ->
                val g = m.groupValues
                Icon(g[1], g[2].toInt(), rowsOf(g[3]), rowsOf(g[4]))
            }.toList()

    @Test
    fun `the reader found every icon of the json`() {
        assertEquals(Regex("\"n\":").findAll(text).count(), icons.size)
        assertTrue(icons.size >= 28, "only ${icons.size} icons")
    }

    @Test
    fun `the kit has every glyph of the json, by name and in its order, and no other`() {
        assertEquals(icons.map { it.name }, PixelGlyphs.ALL.map { it.name })
    }

    @Test
    fun `every glyph is the json cell for cell, outline (off) and filled (on)`() {
        val byName = PixelGlyphs.ALL.associateBy { it.name }
        val wrong =
            icons.flatMap { icon ->
                val glyph = checkNotNull(byName[icon.name]) { "no glyph ${icon.name}" }
                listOf(false to icon.off, true to icon.on).mapNotNull { (filled, want) ->
                    val got = glyph.rows(filled)
                    val form = if (filled) "on" else "off"
                    val said = "${icon.name} $form:\nwant ${want.joinToString(LF)}\ngot  ${got.joinToString(LF)}"
                    said.takeUnless { got == want && want.size == icon.n && want.all { it.length == icon.n } }
                }
            }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a glyph fills the box of its grid, 16 cells 24 dp, 11 cells 16 dp, 32 cells 48 dp, as the box_dp says`() {
        val box =
            Regex("\"box_dp\":\\s*\\{\\s*\"16\":\\s*(\\d+),\\s*\"11\":\\s*(\\d+),\\s*\"32\":\\s*(\\d+)").find(text)
        assertEquals(listOf("24", "16", "48"), checkNotNull(box) { "no box_dp" }.groupValues.drop(1))
        val all = PixelGlyphs.ALL
        all.forEach { assertEquals(mapOf(16 to 24, 11 to 16, 32 to 48).getValue(it.n), it.boxDp, it.name) }
        val small = all.filter { it.n == 11 }.map { it.name }
        assertEquals(listOf("battery16", "case16", "bolt16", "updown", "close"), small)
        assertEquals(listOf("head_side"), all.filter { it.n == 32 }.map { it.name })
    }

    @Test
    fun `the check, the up-down arrows and the head are the rows of the design, the same in both forms`() {
        val check = PixelGlyphs.CHECK
        val updown = PixelGlyphs.UPDOWN
        val head = PixelGlyphs.HEAD_SIDE
        listOf(check, updown, head).forEach { assertEquals(it.rows(false), it.rows(true), it.name) }
        assertEquals("..##.....##.....", check.rows(false)[8])
        assertEquals(".....###........", check.rows(false)[11])
        assertEquals(".....#.....", updown.rows(false)[0])
        assertEquals("..#######..", updown.rows(false)[7])
        assertEquals(".............#######............", head.rows(false)[1])
        assertEquals("...#.......#..................#.", head.rows(false)[18])
        assertEquals("..........#........#............", head.rows(false)[31])
    }

    @Test
    fun `a cell is floor(box px over n) whole pixels and the grid is centred`() {
        val big = PixelGlyphs.HOME
        val small = PixelGlyphs.BOLT16
        val head = PixelGlyphs.HEAD_SIDE
        // 24 dp at 2.625 (420 dpi) = 63 px: 3 px cells, 48 px grid, 7 px in; at 3.0 = 72 px: 4 px cells, 4 in
        assertEquals(3 to 7, big.cellPx(63) to big.originPx(63))
        assertEquals(4 to 4, big.cellPx(72) to big.originPx(72))
        assertEquals(1 to 4, big.cellPx(24) to big.originPx(24))
        // 16 dp at 2.625 = 42 px: 3 px cells, 33 px grid, 4 px in (the odd pixel at the end)
        assertEquals(3 to 4, small.cellPx(42) to small.originPx(42))
        assertEquals(1, big.cellPx(8), "a cell is never under 1 px")
        // 48 dp at 2.625 = 126 px: 3 px cells, 96 px grid, 15 px in; at 3.0 = 144 px: 4 px cells, 8 px in
        assertEquals(3 to 15, head.cellPx(126) to head.originPx(126))
        assertEquals(4 to 8, head.cellPx(144) to head.originPx(144))
    }

    @Test
    fun `the right-to-left chevron is the json's chevron_rtl and the back arrow is mirrored`() {
        val chevron = KitGlyph.CHEVRON
        val back = KitGlyph.BACK
        val rtl = PixelGlyphs.CHEVRON_RTL.rows(false)
        assertEquals(rtl, PixelGlyphs.CHEVRON.mirrored().rows(false))
        assertEquals(rtl, chevron.shapeFor(true).rows(false))
        assertEquals(PixelGlyphs.CHEVRON.rows(false), chevron.shapeFor(false).rows(false))
        assertEquals(PixelGlyphs.BACK.rows(false).map { it.reversed() }, back.shapeFor(true).rows(false))
        val glyphs = KitGlyph.entries
        assertEquals(listOf(chevron, back), glyphs.filter { it.mirrors })
        glyphs.filterNot { it.mirrors }.forEach { assertTrue(it.shapeFor(true) === it.shape, it.name) }
    }

    @Test
    fun `the kit can draw every glyph of the set, and the Assistant tab is the finch (UX-APP-127)`() {
        val glyphs = KitGlyph.entries
        val drawn = glyphs.map { it.shape.name }.toSet()
        assertEquals(PixelGlyphs.ALL.map { it.name }.toSet() - "chevron_rtl", drawn)
        assertEquals(glyphs.size, drawn.size, "two glyphs draw the same shape")
        val tabs = BottomBar.TabGlyph.entries.map { it.glyph.shape.name }
        assertEquals(listOf("home", "bird", "plugins", "settings"), tabs)
        assertEquals("glasses", KitGlyph.EYEGLASSES.shape.name)
    }

    @Test
    fun `the generated text is checked when it is read`() {
        fun rows(word: String) = List(11) { word }.joinToString(" ")
        assertThrows<IllegalArgumentException> { GlyphShape("x", off = "000 000", on = "000 000") }
        assertThrows<IllegalArgumentException> { GlyphShape("x", off = rows("0800"), on = rows("000")) }
        assertThrows<IllegalArgumentException> { GlyphShape("x", off = rows("800"), on = rows("000")) }
        assertThrows<IllegalArgumentException> { GlyphShape("x", off = rows("000"), on = "000") }
        val ok = GlyphShape("x", off = rows("400"), on = rows("001"))
        assertEquals("#..........", ok.rows(false)[0])
        assertEquals("..........#", ok.rows(true)[10])
    }

    @Test
    fun `a 32 cell row has its left-most cell in the sign bit of the Int and no ninth hex digit`() {
        fun rows(word: String) = List(32) { word }.joinToString(" ")
        val glyph = GlyphShape("h", off = rows("80000003"), on = rows("00000000"))
        assertEquals("#" + ".".repeat(29) + "##", glyph.rows(false)[0])
        assertEquals("##" + ".".repeat(29) + "#", glyph.mirrored().rows(false)[0])
        assertEquals(48, glyph.boxDp)
        assertThrows<IllegalArgumentException> { GlyphShape("h", off = rows("100000000"), on = rows("00000000")) }
        assertThrows<IllegalArgumentException> { GlyphShape("h", off = rows("8000000"), on = rows("00000000")) }
    }

    private companion object {
        val ICON =
            Regex(
                "\"([a-z0-9_]+)\":\\s*\\{\\s*\"n\":\\s*(\\d+),\\s*" +
                    "\"off\":\\s*\\[([^\\]]*)],\\s*\"on\":\\s*\\[([^\\]]*)]\\s*}",
            )
        val ROW = Regex("\"([.#]+)\"")
        const val LF = "\n     "
    }
}
