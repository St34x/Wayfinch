// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import app.hudcompanion.uitokens.generated.Size

/**
 * One pixel glyph of the kit's icon set (T1.422; spec 10 section 2 "Icons"): an n x n grid of square cells in two
 * forms, [off] (the outline form) and [on] (the filled form), as one Int per row whose most significant of the n bits
 * is the left-most cell. The data is generated from the design json into [PixelGlyphs]; [GlyphView] draws the cells
 * as whole-pixel squares without anti-aliasing (no vector redraw).
 */
internal class GlyphShape private constructor(
    /** The icon's name in the design json. */
    val name: String,
    /** The outline form, one row per Int, top to bottom. */
    val off: IntArray,
    /** The filled form. */
    val on: IntArray,
) {
    /** From the generated text: rows as space-separated hex words (see [PixelGlyphs]). */
    constructor(name: String, off: String, on: String) : this(name, decode(name, off), decode(name, on))

    /** The cells across and down: 16, 11 or 32. */
    val n: Int = off.size

    /** The dp box the grid fills: 24 for 16 x 16, 16 for 11 x 11, 48 for 32 x 32. */
    val boxDp: Int = checkNotNull(BOX_DP[n]) { "$name: a $n x $n grid has no box" }

    init {
        require(on.size == n) { "$name: the forms differ in size" }
    }

    /** True when the cell at [col], [row] of the [filled] (on) or outline (off) form is inked. */
    fun cell(
        filled: Boolean,
        col: Int,
        row: Int,
    ): Boolean = (((if (filled) on else off)[row] shr (n - 1 - col)) and 1) == 1

    /** The form as the design json writes it: one string per row, '#' inked and '.' empty. */
    fun rows(filled: Boolean): List<String> =
        List(n) { row -> String(CharArray(n) { col -> if (cell(filled, col, row)) '#' else '.' }) }

    /** The same glyph mirrored left to right (a directional glyph in a right-to-left layout). */
    fun mirrored(): GlyphShape = GlyphShape(name, mirror(off), mirror(on))

    private fun mirror(rows: IntArray): IntArray =
        IntArray(n) { r ->
            (0 until n).fold(0) { acc, c -> acc or (((rows[r] shr c) and 1) shl (n - 1 - c)) }
        }

    /**
     * The inked cells of the [filled] or outline form in a box of [boxPx], as whole-pixel rectangles: a run of inked
     * cells in a row is one [InkRun]. The one place that turns the cells into pixels: [GlyphView] and
     * [KitGlyphDrawable] draw exactly these.
     */
    fun inkRuns(
        filled: Boolean,
        boxPx: Int,
    ): List<InkRun> {
        val side = cellPx(boxPx)
        val origin = originPx(boxPx)
        val runs = mutableListOf<InkRun>()
        for (row in 0 until n) {
            var col = 0
            while (col < n) {
                if (!cell(filled, col, row)) {
                    col++
                    continue
                }
                val start = col
                while (col < n && cell(filled, col, row)) col++
                val top = origin + row * side
                runs += InkRun(origin + start * side, top, origin + col * side, top + side)
            }
        }
        return runs
    }

    /**
     * The inked cells of the [filled] or outline form as squares that fill a box of [boxPx] whatever its size (a cell
     * is [boxPx] / n, fractional): the form of an image slot, whose box the layout gives ([KitGlyphDrawable]; the
     * quick row's and the banners' icons were always drawn so). [left] and [top] are where the box starts.
     */
    fun fillSquares(
        filled: Boolean,
        left: Float,
        top: Float,
        boxPx: Float,
    ): List<InkSquare> {
        val side = boxPx / n
        val squares = mutableListOf<InkSquare>()
        for (row in 0 until n) {
            for (col in 0 until n) {
                if (!cell(filled, col, row)) continue
                val x = left + col * side
                val y = top + row * side
                squares += InkSquare(x, y, x + side, y + side)
            }
        }
        return squares
    }

    /** The side of one cell in whole pixels in a box of [boxPx]: floor(box / n), at least 1. */
    fun cellPx(boxPx: Int): Int = maxOf(1, boxPx / n)

    /** The offset of the grid in the box, the same on both axes: the grid is centred, the odd pixel left at the end. */
    fun originPx(boxPx: Int): Int = (boxPx - cellPx(boxPx) * n) / 2

    private companion object {
        val BOX_DP =
            mapOf(
                PixelGrid.LARGE to Size.Phone.ICON_DP,
                PixelGrid.SMALL to Size.Phone.ICON_S_DP,
                PixelGrid.HUGE to KitGeometry.ICON_L_DP,
            )

        fun decode(
            name: String,
            text: String,
        ): IntArray {
            val words = text.split(' ')
            val n = words.size
            require(n in BOX_DP) { "$name: $n rows, want 16, 11 or 32" }
            return words
                .map { word ->
                    require(word.length == (n + HEX_BITS - 1) / HEX_BITS) { "$name: row $word is not $n bits of hex" }
                    val bits = word.toLong(HEX) // a 32-cell row can have the sign bit of an Int set
                    require(bits ushr n == 0L) { "$name: row $word is wider than $n cells" }
                    bits.toInt()
                }.toIntArray()
        }

        const val HEX = 16
        const val HEX_BITS = 4
    }
}

/** One rectangle of ink in pixels of the glyph's box: [left] and [top] inclusive, [right] and [bottom] exclusive. */
internal data class InkRun(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** One square of ink in pixels as floats (an image slot's cell, see [GlyphShape.fillSquares]). */
internal data class InkSquare(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * The grid sizes of the icon set (spec 10 section 2): 16 x 16 cells in the 24 dp box, 11 x 11 in the 16 dp box, and
 * 32 x 32 in the 48 dp box (the head of the angle fan: the same 1.5 dp cell as the 16 x 16 glyphs).
 */
internal object PixelGrid {
    const val LARGE = 16
    const val SMALL = 11
    const val HUGE = 32
}
