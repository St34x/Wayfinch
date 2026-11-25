// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The quick row, the Brightness slider and the Home banners draw their icons from [KitGlyph], the one icon set: the
 * four quick glyphs (`BRIGHTNESS`, `SILENT`, `POSITION`, `CHEVRON`) and the six banner glyphs equal, cell for cell,
 * the hand copies they replaced (frozen below as they were in `QuickIcons` and `BannerGlyph`), and the pixels the kit
 * puts on an image slot equal, pixel for pixel, what the old icon drew in every box size.
 */
class KitGlyphTest {
    @Test
    fun `the sun, Silent mode, Screen position and the chevron equal the deleted quick row rows cell for cell`() {
        assertEquals(SUN_ON, KitGlyph.BRIGHTNESS.shape.rows(true), "sun, solid")
        assertEquals(SILENT_OFF, KitGlyph.SILENT.shape.rows(false), "Silent mode, outline")
        assertEquals(SILENT_ON, KitGlyph.SILENT.shape.rows(true), "Silent mode, solid")
        assertEquals(POSITION, KitGlyph.POSITION.shape.rows(false), "Screen position")
        assertEquals(CHEVRON, KitGlyph.CHEVRON.shape.rows(false), "chevron")
    }

    @Test
    fun `the chevron mirrors in a right-to-left layout as the deleted icon did`() {
        assertTrue(KitGlyph.CHEVRON.mirrors)
        assertEquals(CHEVRON.map { it.reversed() }, KitGlyph.CHEVRON.shapeFor(true).rows(false))
        assertEquals(CHEVRON, KitGlyph.CHEVRON.shapeFor(false).rows(false))
        listOf(KitGlyph.BRIGHTNESS, KitGlyph.SILENT, KitGlyph.POSITION).forEach { assertTrue(!it.mirrors, "$it") }
    }

    @Test
    fun `the six banner glyphs equal the deleted hex rows of the banner copy (off form)`() {
        val banners =
            mapOf(
                KitGlyph.ERROR to "0000 07e0 1818 2004 4182 4182 4182 4182 4182 4002 4182 4182 2004 1818 07e0 0000",
                KitGlyph.SYSTEM_UPDATE to
                    "0000 0ff0 1008 1008 1188 1188 1188 1188 17e8 13c8 1188 1008 1008 1ff8 0ff0 0000",
                KitGlyph.LINK_OFF to
                    "0000 4000 2000 1000 3b80 4440 425c 4342 4282 3ac2 0222 01f4 0008 0004 0002 0000",
                KitGlyph.HELP to "0000 07e0 1818 23c4 4662 4062 40c2 4182 4182 4002 4182 4182 2004 1818 07e0 0000",
                KitGlyph.CLOUD_OFF to
                    "0000 4000 2000 1000 0bc0 0420 0610 1908 2084 2044 2024 1ff0 0008 0004 0002 0000",
                KitGlyph.NOTIFICATIONS_OFF to
                    "0000 4180 23c0 1420 0810 0c10 0a10 0910 0890 1048 3fec 0010 03c8 0184 0002 0000",
            )
        banners.forEach { (glyph, hex) ->
            val rows = hex.split(' ').map { word -> cells(word.toInt(16)) }
            assertEquals(rows, glyph.shape.rows(false), glyph.name)
        }
    }

    @Test
    fun `the image-slot drawable puts the very pixels of the deleted icon on every box, 63 and 72 px too`() {
        val old =
            listOf(
                SUN_ON to (KitGlyph.BRIGHTNESS to true),
                SILENT_OFF to (KitGlyph.SILENT to false),
                SILENT_ON to (KitGlyph.SILENT to true),
                POSITION to (KitGlyph.POSITION to false),
                CHEVRON to (KitGlyph.CHEVRON to false),
            )
        // 24 dp at 1.0, 2.0, 2.625 (420 dpi), 3.0, 3.5 and 4.0
        for (box in listOf(24, 48, 63, 72, 84, 96)) {
            for ((rows, kit) in old) {
                val (glyph, filled) = kit
                val squares = glyph.shape.fillSquares(filled, 0f, 0f, box.toFloat())
                assertEquals(deletedIcon(rows, box), raster(squares, box), "${glyph.name} filled=$filled in $box px")
            }
        }
    }

    @Test
    fun `the image-slot drawable fills its box, a GlyphView keeps the approved whole-pixel cells in its own`() {
        // 24 dp at 2.625 (420 dpi) = 63 px: the slot icon spans the box, the view draws 3 px cells, a 48 px grid
        val squares = KitGlyph.POSITION.shape.fillSquares(false, 10f, 20f, 63f)
        assertEquals(10f + 3 * 63f / 16f, squares.minOf { it.left })
        assertEquals(20f + 15 * 63f / 16f, squares.maxOf { it.bottom })
        val runs = KitGlyph.POSITION.shape.inkRuns(false, 63)
        assertTrue(runs.all { it.left >= 7 && it.top >= 7 && it.right <= 55 && it.bottom <= 55 }, "inside the grid")
        assertTrue(runs.all { (it.left - 7) % 3 == 0 && (it.top - 7) % 3 == 0 && it.bottom - it.top == 3 })
        // a cell is never under one pixel
        val tiny = KitGlyph.CHEVRON.shape.inkRuns(false, 8)
        assertEquals(1, tiny.minOf { it.bottom - it.top })
    }

    /** What `PixelIcon` drew in a [box] px square: float cells, an unsmoothed rectangle covers the rounded pixels. */
    private fun deletedIcon(
        rows: List<String>,
        box: Int,
    ): List<Boolean> {
        val cell = box / 16f
        val squares = mutableListOf<InkSquare>()
        rows.forEachIndexed { r, line ->
            line.forEachIndexed { c, ch ->
                if (ch == '#') squares += InkSquare(c * cell, r * cell, c * cell + cell, r * cell + cell)
            }
        }
        return raster(squares, box)
    }

    /** The pixels an unsmoothed rectangle covers: each edge rounds half up. */
    private fun raster(
        squares: List<InkSquare>,
        box: Int,
    ): List<Boolean> {
        val pixels = BooleanArray(box * box)
        for (square in squares) {
            for (y in round(square.top) until round(square.bottom)) {
                for (x in round(square.left) until round(square.right)) pixels[y * box + x] = true
            }
        }
        return pixels.toList()
    }

    private fun round(value: Float): Int = Math.floor(value + 0.5).toInt()

    private fun cells(bits: Int): String = String(CharArray(16) { if (((bits shr (15 - it)) and 1) == 1) '#' else '.' })

    private companion object {
        val SUN_ON =
            listOf(
                "................",
                ".......##.......",
                ".......##.......",
                "...#........#...",
                "....#......#....",
                "......####......",
                ".....######.....",
                ".##..######..##.",
                ".##..######..##.",
                ".....######.....",
                "......####......",
                "....#......#....",
                "...#........#...",
                ".......##.......",
                ".......##.......",
                "................",
            )

        val SILENT_OFF =
            listOf(
                "................",
                "................",
                ".....##.....##..",
                "...##.#.....##..",
                "..#...#.........",
                "..#...#.........",
                ".#....#.........",
                ".#.....#........",
                ".#.....#........",
                ".#......###.....",
                ".#.........###..",
                "..#.........#...",
                "..#.........#...",
                "...##.....##....",
                ".....#####......",
                "................",
            )

        val SILENT_ON =
            listOf(
                "................",
                "................",
                ".....##.....##..",
                "...####.....##..",
                "..#####.........",
                "..#####.........",
                ".######.........",
                ".#######........",
                ".#######........",
                ".##########.....",
                ".#############..",
                "..###########...",
                "..###########...",
                "...#########....",
                ".....#####......",
                "................",
            )

        val POSITION =
            listOf(
                "................",
                ".......##.......",
                "......#..#......",
                ".....#....#.....",
                "................",
                "....########....",
                "...#........#...",
                "...#........#...",
                "...#........#...",
                "...#........#...",
                "....########....",
                "................",
                ".....#....#.....",
                "......#..#......",
                ".......##.......",
                "................",
            )

        val CHEVRON =
            listOf(
                "................",
                "................",
                "................",
                ".....##.........",
                "......##........",
                ".......##.......",
                "........##......",
                ".........##.....",
                "........##......",
                ".......##.......",
                "......##........",
                ".....##.........",
                "................",
                "................",
                "................",
                "................",
            )
    }

    @Test
    fun `the mic is the DICT-1 sheet's glyph cell for cell, outline when idle and filled while listening`() {
        val off =
            (
                "................ ......####...... .....#....#..... .....#....#..... " +
                    ".....#....#..... .....#....#..... ..#..#....#..#.. ..#..#....#..#.. " +
                    "..#...####...#.. ...#........#... ....##....##.... ......####...... " +
                    ".......##....... .......##....... .....######..... ................"
            ).split(" ")
        val filledRows = setOf(2, 3, 4, 5, 6, 7)
        val on = off.mapIndexed { i, row -> if (i in filledRows) row.replace("#....#", "######") else row }
        assertEquals(off, KitGlyph.MIC.shape.rows(false), "mic, outline")
        assertEquals(on, KitGlyph.MIC.shape.rows(true), "mic, filled")
    }

    @Test
    fun `the paperclip, the page and the x are the attachments sheet's rows, one form each`() {
        val attach =
            (
                "................ ................ ..........##.... .........##.#... " +
                    "........#....#.. .......#.....#.. ......#..###.... .....#..##.#.... " +
                    "....#..##.##.... ...#..##.##..... ..##.##.##...... ..#....##....... " +
                    "..#...##........ ...####......... ................ ................"
            ).split(" ")
        val close =
            (
                "........... ........... ..#.....#.. ...#...#... ....#.#.... .....#..... " +
                    "....#.#.... ...#...#... ..#.....#.. ........... ..........."
            ).split(" ")
        assertEquals(attach, KitGlyph.ATTACH.shape.rows(false), "attach")
        assertEquals(close, KitGlyph.CLOSE.shape.rows(false), "close")
        assertEquals(16, KitGlyph.FILE.shape.n)
        listOf(KitGlyph.ATTACH, KitGlyph.FILE, KitGlyph.CLOSE).forEach {
            assertEquals(it.shape.rows(false), it.shape.rows(true), "${it.name}: no filled form of its own")
        }
    }

    @Test
    fun `expand and collapse are the two diagonal arrow pairs of spec section 7, 16 cells, 24 dp`() {
        val expand =
            (
                "................ ................ ........######.. ............##.. " +
                    "...........#.#.. ..........#..#.. .........#...#.. ........#....#.. " +
                    "..#....#........ ..#...#......... ..#..#.......... ..#.#........... " +
                    "..##............ ..######........ ................ ................"
            ).split(" ")
        val collapse =
            (
                "................ ................ ........#....#.. ........#...#... " +
                    "........#..#.... ........#.#..... ........##...... ........######.. " +
                    "..######........ ......##........ .....#.#........ ....#..#........ " +
                    "...#...#........ ..#....#........ ................ ................"
            ).split(" ")
        assertEquals(expand, KitGlyph.EXPAND.shape.rows(false), "expand")
        assertEquals(collapse, KitGlyph.COLLAPSE.shape.rows(false), "collapse")
        listOf(KitGlyph.EXPAND, KitGlyph.COLLAPSE).forEach {
            assertEquals(16, it.shape.n, it.name)
            assertEquals(24, it.shape.boxDp, "${it.name}: the 24 dp box")
            assertEquals(it.shape.rows(false), it.shape.rows(true), "${it.name}: no filled form of its own")
            assertEquals(false, it.mirrors, "${it.name}: diagonal, not a direction of reading")
        }
    }
}
