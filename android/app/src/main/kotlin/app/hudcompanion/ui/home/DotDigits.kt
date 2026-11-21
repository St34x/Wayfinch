// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.uitokens.generated.Hud

/**
 * The big two-row clock of the phone's copy of the glasses dashboard (GS-4; references R07 and R11 frame 1: hours over
 * minutes, every stroke a fine dot lattice, green on black, nothing lit between the dots): two digits as one 1-bit
 * [PageImage], each digit a 5 x 7 cell grid, one empty column between the two, every lit cell a [Hud.Dot.XL_PITCH_PX]
 * square filled with square [Hud.Dot.XL_DOT_PX] dots [Hud.Dot.XL_FILL_PITCH_PX] apart, centred in the cell (the
 * `hud.dot` tokens; R07 / R11 measured a lattice of 2.8-3.2 lens px and strokes about three dots thick). The cell grids
 * are this project's own dot-matrix digits (drawn from scratch for T1.252, generic 5 x 7 convention); no vendor font,
 * bitmap or asset is read. Phone only: nothing here is sent to the glasses.
 */
internal object DotDigits {
    /** The width of one digit: its five cell columns. */
    val DIGIT_WIDTH_PX: Int = DIGIT_COLS * Hud.Dot.XL_PITCH_PX

    /** The width of a [pair] tile: two digits and the gap column. */
    val PAIR_WIDTH_PX: Int = (DIGIT_COLS * 2 + GAP_COLS) * Hud.Dot.XL_PITCH_PX

    /** The height of a [pair] tile: the seven cell rows. */
    val HEIGHT_PX: Int = DIGIT_ROWS * Hud.Dot.XL_PITCH_PX

    /** Dots per cell side: as many lattice steps as fit the cell. */
    private val DOTS_PER_CELL: Int = Hud.Dot.XL_PITCH_PX / Hud.Dot.XL_FILL_PITCH_PX

    /** The lit span of the lattice in one cell (first dot's start to last dot's end). */
    private val LATTICE_SPAN: Int = (DOTS_PER_CELL - 1) * Hud.Dot.XL_FILL_PITCH_PX + Hud.Dot.XL_DOT_PX

    /** The unlit margin before the lattice, so it sits centred in its cell. */
    private val LATTICE_INSET: Int = (Hud.Dot.XL_PITCH_PX - LATTICE_SPAN) / 2

    /** The tile of [digits] (two characters `0`-`9`; any other character leaves its cells unlit). */
    fun pair(digits: String): PageImage {
        val lit = BooleanArray(PAIR_WIDTH_PX * HEIGHT_PX)
        digits.take(2).forEachIndexed { index, digit ->
            digit.digitToIntOrNull()?.let { draw(lit, GRIDS[it], index * (DIGIT_COLS + GAP_COLS)) }
        }
        return PageImage(PAIR_WIDTH_PX, HEIGHT_PX, lit)
    }

    /** True when the offset [at] (0 until [Hud.Dot.XL_PITCH_PX]) inside a lit cell falls on a dot of the lattice. */
    fun onLattice(at: Int): Boolean {
        val from = at - LATTICE_INSET
        return from in 0 until LATTICE_SPAN && from % Hud.Dot.XL_FILL_PITCH_PX < Hud.Dot.XL_DOT_PX
    }

    /** Lights the cells of one digit's [rows] with its first cell column at [left]. */
    private fun draw(
        lit: BooleanArray,
        rows: List<String>,
        left: Int,
    ) {
        rows.forEachIndexed { row, cells ->
            cells.forEachIndexed { col, cell -> if (cell == INK) fill(lit, left + col, row) }
        }
    }

    /** Lights the dot lattice of cell ([col], [row]): the pixels on the lattice in both directions ([onLattice]). */
    private fun fill(
        lit: BooleanArray,
        col: Int,
        row: Int,
    ) {
        val pitch = Hud.Dot.XL_PITCH_PX
        val dots = (0 until pitch).filter(::onLattice)
        for (y in dots) {
            for (x in dots) lit[(row * pitch + y) * PAIR_WIDTH_PX + col * pitch + x] = true
        }
    }

    /**
     * The digits 0-9, one string per cell row, `#` lit (the project's own set, see the KDoc above); [DotText] writes
     * the small digits from the same grids.
     */
    val GRIDS: List<List<String>> =
        listOf(
            listOf(".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."),
            listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."),
            listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
            listOf("####.", "....#", "....#", ".###.", "....#", "....#", "####."),
            listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
            listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
            listOf(".###.", "#....", "#....", "####.", "#...#", "#...#", ".###."),
            listOf("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."),
            listOf(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."),
            listOf(".###.", "#...#", "#...#", ".####", "....#", "....#", ".###."),
        )
}

private const val DIGIT_COLS = 5
private const val DIGIT_ROWS = 7
private const val GAP_COLS = 1
private const val INK = '#'
