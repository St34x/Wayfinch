// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.glasses.page.ImageBox
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.Space

/**
 * The four corners of the left status part of the phone's copy of the glasses dashboard (MIRROR-DASH), after the
 * vendor Watchface preview R45 (operator 2026-11-16: THE reference for the left part; its card maps onto the
 * 216 x 288 left part, measured by pixel). Every value is live; the reference
 * values (`Sat 24`, `27c`, `10`, three of five bars) are examples and never drawn as such. Text in the dot font of
 * [DotText] at the `hud.dot.s` pitch (seven rows: 14 px caps, R45 12-13 px).
 * - date top left (R45: weekday and day of month, no month), at the left margin `space.hud.l` (R45 15 px) and
 *   `space.hud.l` + `space.hud.s` from the top (R45 20 px);
 * - battery top right (R45, measured by pixel: one grid of 16 x 5 cells at the date's cell, no outline, no charging
 *   glyph): a five-row `G`, two empty columns, five bars one cell wide and one cell apart, the fifth three rows tall
 *   and centred (lit like the others at 100 %, R16), centred on the date's caps, right-aligned to the right margin
 *   (R45 15 px); the level rounded up to fifths is lit, the other bars go to the [UNLIT] box, which the mirror paints
 *   in the dim ink (R45: light grey); an unknown level shows `G --`;
 * - weather bottom left (R45: cloud + `27c`) and unread count bottom right (R45: bell + `10`), glyph and value
 *   `space.hud.m` apart (R45 9.5-10.7 px), the value's caps ending `space.hud.l` + `space.hud.s` above the bottom
 *   (R45 20 px), the glyph centred on them; no source: the glyph and `--`. WEATHER-PHONE: the weather glyph follows
 *   the condition ([WeatherGlyphs]), the cloud while there is no value.
 */
internal object CopyCorners {
    /** The box of the battery's unlit bars, on the battery's own box; the mirror paints it in the dim ink. */
    const val UNLIT = "battery-unlit"

    private const val W = CopyLayout.LEFT_W
    private const val MARGIN = Space.Hud.L_PX
    private const val TOP = Space.Hud.L_PX + Space.Hud.S_PX
    private const val BASE = Hud.Canvas.H_PX - Space.Hud.L_PX - Space.Hud.S_PX
    private const val CELL = Hud.Dot.S_PITCH_PX
    private val CAPS = DotText.text("0").size * CELL

    /** Glyph to value in the bottom corners. */
    private const val GAP = Space.Hud.M_PX

    /** The battery label's letters as R45 draws them: five rows (its `G` read cell by cell on the card). */
    private val SMALL: Map<Char, List<String>> = mapOf('G' to listOf(".###.", "#....", "#..##", "#...#", ".###."))

    /** The date, battery, weather and unread boxes of the left part with their tiles; [text] resolves a resource. */
    fun left(
        date: String,
        status: MirrorStatus,
        text: (Int) -> String,
    ): Map<ImageBox, PageImage> {
        val none = text(R.string.app_home_copy_none)
        val label = text(R.string.app_home_copy_battery_label)
        val count = words(status.unread?.toString() ?: none)
        val unread = CopyDrawing.beside(CopyDrawing.glyph(DotText.BELL, CELL), count, GAP)
        val battery = batteryTile(status.battery, label, none)
        val batteryBox = box("battery", W - MARGIN - battery.width, TOP + (CAPS - battery.height) / 2, battery)
        val dateTile = words(date)
        val tiles = linkedMapOf(box("date", MARGIN, TOP, dateTile) to dateTile, batteryBox to battery)
        status.battery?.let { tiles[ImageBox(UNLIT, batteryBox.rect)] = layer(it, label, lit = false) }
        val cell = status.temperature
        val sky = CopyDrawing.glyph(cell?.glyph ?: DotText.CLOUD, CELL)
        val weather = CopyDrawing.beside(sky, words(cell?.text ?: none), GAP)
        tiles[box("weather", MARGIN, BASE - (weather.height + CAPS) / 2, weather)] = weather
        tiles[box("unread", W - MARGIN - unread.width, BASE - (unread.height + CAPS) / 2, unread)] = unread
        return tiles
    }

    /** The battery of R45 at [level] (null: unknown): [label] and the lit bars, or [label] and [none]. */
    fun batteryTile(
        level: Int?,
        label: String,
        none: String,
    ): PageImage =
        level?.let { layer(it, label, lit = true) }
            ?: CopyDrawing.beside(CopyDrawing.glyph(small(label), CELL), words(none), LABEL_GAP * CELL)

    /** The lit bars at [level] (0..100): rounded up to fifths (1-20 % one, 81-100 % five, 0 % none). */
    fun batterySegments(level: Int): Int = (level.coerceIn(0, PERCENT) * BARS + PERCENT - 1) / PERCENT

    /**
     * One layer of the R45 battery grid at [level]: [lit] = the [label] and the lit bars, else the unlit bars alone
     * (the label's cells left empty), so both layers have one size and lie on one box.
     */
    private fun layer(
        level: Int,
        label: String,
        lit: Boolean,
    ): PageImage {
        val on = batterySegments(level)
        val head = small(label)
        val rows =
            List(ROWS) { row ->
                val start = if (lit) head[row] else BLANK.repeat(head[row].length)
                val bars = (0 until BARS).joinToString(BLANK) { if (inked(it, row, on, lit)) INK else BLANK }
                start + BLANK.repeat(LABEL_GAP) + bars
            }
        return CopyDrawing.glyph(rows, CELL)
    }

    /** True when bar [bar] has a cell in [row] (the fifth only in the middle three) and belongs to the [lit] layer. */
    private fun inked(
        bar: Int,
        row: Int,
        on: Int,
        lit: Boolean,
    ): Boolean = (bar < BARS - 1 || row in 1 until ROWS - 1) && (bar < on) == lit

    /** [text] in the five-row letters of the R45 battery, one empty column apart (an unknown letter: a gap). */
    private fun small(text: String): List<String> =
        List(ROWS) { row -> text.map { SMALL[it]?.get(row) ?: BLANK.repeat(LETTER_COLS) }.joinToString(BLANK) }

    private fun words(value: String): PageImage = CopyDrawing.glyph(DotText.text(value), CELL)

    private fun box(
        id: String,
        x: Int,
        y: Int,
        tile: PageImage,
    ): ImageBox = ImageBox(id, PageRect(x, y, tile.width, tile.height))
}

/** R45: the battery grid's rows, its bars, the empty columns between the `G` and the first bar, a letter's width. */
private const val ROWS = 5
private const val BARS = 5
private const val LABEL_GAP = 2
private const val LETTER_COLS = 5
private const val PERCENT = 100
private const val INK = "#"
private const val BLANK = "."
