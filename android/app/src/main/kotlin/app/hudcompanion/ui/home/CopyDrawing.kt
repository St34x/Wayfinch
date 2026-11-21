// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageRect

/**
 * Pure 1-bit drawing helpers of the phone's copy of the glasses screen (GS-4): a rounded outline (the widget card of
 * reference R08, the Even AI band of R15), a cell-grid glyph at a cell size (the battery icon, the waveform) and
 * a tile with a rectangle blanked (what lies under the R15 band). Phone only: nothing here is sent to the glasses.
 */
internal object CopyDrawing {
    /** A [width] x [height] ring [stroke] px thick with outer corner [radius] px, lit on the ring only. */
    fun outline(
        width: Int,
        height: Int,
        stroke: Int,
        radius: Int,
    ): PageImage {
        val outer = RoundBox(0, 0, width, height, radius)
        val inner = RoundBox(stroke, stroke, width - stroke, height - stroke, maxOf(radius - stroke, 0))
        val lit = BooleanArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) lit[y * width + x] = outer.has(x, y) && !inner.has(x, y)
        }
        return PageImage(width, height, lit)
    }

    /** The glyph [rows] (`#` inked) with every cell a [cell] x [cell] px square. */
    fun glyph(
        rows: List<String>,
        cell: Int,
    ): PageImage {
        val width = (rows.maxOfOrNull { it.length } ?: 0) * cell
        val height = rows.size * cell
        val lit = BooleanArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) lit[y * width + x] = rows[y / cell].getOrNull(x / cell) == INK
        }
        return PageImage(width, height, lit)
    }

    /**
     * [left] and [right] side by side, [gap] px apart, each centred on the height of the taller one (an icon and its
     * value in a corner of the dashboard, R45).
     */
    fun beside(
        left: PageImage,
        right: PageImage,
        gap: Int,
    ): PageImage {
        val width = left.width + gap + right.width
        val height = maxOf(left.height, right.height)
        val lit = BooleanArray(width * height)
        paste(lit, width, left, 0 to (height - left.height) / 2)
        paste(lit, width, right, left.width + gap to (height - right.height) / 2)
        return PageImage(width, height, lit)
    }

    /** Lights in [lit] (a picture [width] px wide) every lit pixel of [tile] with its top-left corner at [at]. */
    private fun paste(
        lit: BooleanArray,
        width: Int,
        tile: PageImage,
        at: Pair<Int, Int>,
    ) {
        for (y in 0 until tile.height) {
            for (x in 0 until tile.width) if (tile.isLit(x, y)) lit[(at.second + y) * width + at.first + x] = true
        }
    }

    /** [tile] placed at [at] with every pixel inside [blank] (canvas coordinates) unlit. */
    fun blanked(
        tile: PageImage,
        at: PageRect,
        blank: PageRect,
    ): PageImage {
        val lit = BooleanArray(tile.width * tile.height)
        for (y in 0 until tile.height) {
            for (x in 0 until tile.width) {
                lit[y * tile.width + x] = !contains(blank, at.x + x, at.y + y) && tile.isLit(x, y)
            }
        }
        return PageImage(tile.width, tile.height, lit)
    }

    /** True when the rectangles [a] and [b] share a pixel. */
    fun overlaps(
        a: PageRect,
        b: PageRect,
    ): Boolean = a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height

    private fun contains(
        rect: PageRect,
        x: Int,
        y: Int,
    ): Boolean = x >= rect.x && x < rect.x + rect.width && y >= rect.y && y < rect.y + rect.height
}

/** A rectangle [left]..[right], [top]..[bottom] (exclusive ends) with corner [radius]. */
private data class RoundBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val radius: Int,
) {
    /** True when the centre of pixel ([x], [y]) lies inside the rounded rectangle. */
    fun has(
        x: Int,
        y: Int,
    ): Boolean {
        if (x !in left until right || y !in top until bottom) return false
        val px = x + HALF
        val py = y + HALF
        val cx = px.coerceIn(left + radius.toFloat(), right - radius.toFloat())
        val cy = py.coerceIn(top + radius.toFloat(), bottom - radius.toFloat())
        return (px - cx) * (px - cx) + (py - cy) * (py - cy) <= radius.toFloat() * radius
    }
}

private const val INK = '#'
private const val HALF = 0.5f
