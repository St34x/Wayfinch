// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.shell.kit.StatusCard

/**
 * The tile grid of Home (operator 2026-11-15: the glasses tile is the sample for every plugin tile; half the width,
 * tall, two tiles per row). Tile 0 is the glasses tile, tiles 1.. the plugin tiles in the order given; [rows] cuts
 * them into rows of two ([StatusCard.COLUMNS]), or of one in the one-column mode (PS-21 7.2: font scale >= 150 %, a
 * column under 156 dp). A last row of one tile in the two-column mode is that tile alone in the start half; the end
 * half stays empty, the tile never grows to full width. Pure, so a JVM test pins the order and the row length.
 */
internal object HomeTileGrid {
    /** The tile indexes of each row, in reading order: [[0, 1], [2, 3], ...] or [[0], [1], ...]. */
    fun rows(
        tileCount: Int,
        oneColumn: Boolean,
    ): List<List<Int>> = (0 until tileCount).chunked(if (oneColumn) 1 else StatusCard.COLUMNS)
}
