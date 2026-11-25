// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val OUTLINE_CELLS = 48
private const val FILLED_CELLS = 72

/** The `send` glyph of the kit's pixel set (I-118): the dart of today's Send as cells on the 16 grid. */
class SendGlyphTest {
    private val outline =
        listOf(
            "................",
            "................",
            "..##............",
            "...###..........",
            "...#####........",
            "....#..####.....",
            "....##....###...",
            ".....#......###.",
            ".....#......###.",
            "....##....###...",
            "....#..####.....",
            "...#####........",
            "...###..........",
            "..##............",
            "................",
            "................",
        )

    private val shape = KitGlyph.SEND.shape

    private fun cells(rows: List<String>): Int = rows.sumOf { row -> row.count { it == '#' } }

    @Test
    fun `send is the 16 x 16 dart, 48 cells as an outline and 72 filled, the same top and bottom`() {
        assertEquals(PixelGrid.LARGE, shape.n)
        assertEquals(24, shape.boxDp)
        assertEquals(outline, shape.rows(false))
        assertEquals(OUTLINE_CELLS, cells(shape.rows(false)))
        assertEquals(FILLED_CELLS, cells(shape.rows(true)))
        assertEquals(shape.rows(false), shape.rows(false).reversed())
        assertEquals(shape.rows(true), shape.rows(true).reversed())
    }

    @Test
    fun `send is whole square pixels at 1x 2x and 3x, floor of the box over 16, centred`() {
        val wanted = mapOf(24 to Triple(1, 16, 4), 48 to Triple(3, 48, 0), 72 to Triple(4, 64, 4))
        for ((box, want) in wanted) {
            val (cell, width, origin) = want
            assertEquals(cell, shape.cellPx(box), "cell at $box px")
            assertEquals(origin, shape.originPx(box), "origin at $box px")
            val runs = shape.inkRuns(filled = false, boxPx = box)
            assertTrue(runs.all { (it.bottom - it.top) == cell }, "cell height at $box px")
            assertTrue(runs.all { (it.right - it.left) % cell == 0 }, "cell width at $box px")
            assertEquals(width, cell * shape.n, "glyph width at $box px")
            assertTrue(runs.all { it.left >= origin && it.right <= origin + width }, "inside across at $box px")
            assertTrue(runs.all { it.top >= origin && it.bottom <= origin + width }, "inside down at $box px")
            assertEquals(OUTLINE_CELLS * cell * cell, runs.sumOf { (it.right - it.left) * (it.bottom - it.top) })
        }
    }

    @Test
    fun `send is not drawn like any other glyph of the set`() {
        val others = KitGlyph.entries.filter { it != KitGlyph.SEND }
        assertTrue(others.none { it.shape.rows(false) == shape.rows(false) })
        assertTrue(!KitGlyph.SEND.mirrors)
    }
}
