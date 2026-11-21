// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.glasses.page.PageRect
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesState
import app.hudcompanion.uitokens.generated.Color
import app.hudcompanion.uitokens.generated.Hud
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * The left status part of the copy against the vendor Watchface preview R45 (MIRROR-DASH; pixel measurements of
 * R45 mapped onto the 216 x 288 left part): date top left, `G` and five bars top
 * right, cloud and temperature bottom left, bell and count bottom right, the clock block centred at 0.48 of the
 * height. Every value is live: each input changes the drawing, an unknown value draws `--`; planted negatives (a copy
 * that hard-codes the reference's example values, a level-blind battery) must be rejected by the same oracles.
 */
class MirrorCornersTest {
    private val up = GlassesMirror(link = GlassesState.G5_CONNECTED)
    private val clock = MirrorClock("Mon 16", "09", "40")
    private val status = MirrorStatus(battery = 90, unread = 4, temperature = WeatherCell(DotText.CLOUD, "12c"))
    private val r45Status = MirrorStatus(55, 10, WeatherCell(WeatherGlyphs.PARTLY_DAY, "27c"))
    private val left = CopyLayout.LEFT_W

    /** A fake `getString`: the copy's own resources as in `strings_home.xml`, any other id as `s<id>`. */
    private val text: (Int) -> String = { id ->
        when (id) {
            R.string.app_home_copy_none -> "--"
            R.string.app_home_copy_battery_label -> "G"
            R.string.app_home_copy_temperature -> "%1\$dc"
            else -> "s$id"
        }
    }

    private fun copy(
        clock: MirrorClock = this.clock,
        status: MirrorStatus = this.status,
    ): GlassesPicture = mirrorCopy(up, clock, status, text)

    private fun tile(
        picture: GlassesPicture,
        id: String,
    ): PageImage = picture.images.getValue(id)

    private fun box(
        picture: GlassesPicture,
        id: String,
    ): PageRect =
        picture.layout.images
            .single { it.id == id }
            .rect

    private fun lit(tile: PageImage): List<Pair<Int, Int>> =
        (0 until tile.height).flatMap { y -> (0 until tile.width).filter { tile.isLit(it, y) }.map { it to y } }

    /** The tile of [words] in the dot font at [cell] px per cell. */
    private fun words(
        words: String,
        cell: Int = Hud.Dot.S_PITCH_PX,
    ) = CopyDrawing.glyph(DotText.text(words), cell)

    @Test
    fun `the date is weekday and day of month in the dot font at the R45 top-left place and follows the clock`() {
        val picture = copy()
        assertEquals(lit(words("Mon 16")), lit(tile(picture, "date")), "the dot font, no month")
        val at = box(picture, "date")
        val ink = lit(tile(picture, "date"))
        assertTrue(at.x + ink.minOf { it.first } in R45_MARGIN, "R45: ink from 15 of 216 (${at.x})")
        assertTrue(at.y + ink.minOf { it.second } in R45_TOP, "R45: ink from 20 of 288 (${at.y})")
        val next = copy(clock = clock.copy(date = "Tue 17"))
        assertNotEquals(lit(tile(picture, "date")), lit(tile(next, "date")), "the date follows the phone clock")
    }

    @Test
    fun `the battery lights its five bars by the live level, rounded up to fifths`() {
        val want = mapOf(-5 to 0, 0 to 0, 1 to 1, 20 to 1, 21 to 2, 40 to 2, 41 to 3, 60 to 3, 61 to 4, 81 to 5)
        (want + mapOf(100 to 5, 150 to 5)).forEach { (level, n) ->
            assertEquals(n, CopyCorners.batterySegments(level), "level $level")
            assertEquals(List(BARS) { it < n }, solidBars(CopyCorners.batteryTile(level, "G", "--")), "level $level")
            val unlit = tile(copy(status = status.copy(battery = level)), CopyCorners.UNLIT)
            assertEquals(List(BARS) { it >= n }, solidBars(unlit), "level $level: the other bars are the unlit ones")
        }
        val low = copy(status = status.copy(battery = 15))
        assertNotEquals(lit(tile(copy(), "battery")), lit(tile(low, "battery")), "the bars follow the level")
    }

    @Test
    fun `the battery is the R45 grid - a five-row G and five thin bars top right, unknown shows G and two dashes`() {
        val picture = copy(status = status.copy(battery = 55))
        val at = box(picture, "battery")
        assertEquals(at, box(picture, CopyCorners.UNLIT), "the unlit bars lie on the battery's own box")
        assertEquals(left - R45_RIGHT_MARGIN, at.x + at.width, "right-aligned to the right margin")
        val date = box(picture, "date")
        val caps = DotText.text("0").size * cell
        assertEquals(date.y + caps / 2, at.y + at.height / 2, "centred on the date's caps")
        assertEquals(lit(CopyDrawing.glyph(R45_LIT, cell)), lit(tile(picture, "battery")), "R45 at 3 of 5: G + 3")
        assertEquals(lit(CopyDrawing.glyph(R45_UNLIT, cell)), lit(tile(picture, CopyCorners.UNLIT)), "the other 2")
        val unknown = copy(status = status.copy(battery = null))
        val g = CopyDrawing.glyph(R45_LIT.map { it.take(G_COLS) }, cell)
        assertEquals(lit(CopyDrawing.beside(g, words("--"), GAP_G)), lit(tile(unknown, "battery")), "unknown: G --")
        assertFalse(CopyCorners.UNLIT in unknown.images, "unknown: no unlit bars")
    }

    @Test
    fun `the unlit bars are painted in the dim ink, the HUD's dim share of the live ink`() {
        val screen = mirrorScreen(up, clock, status.copy(battery = 55), text)
        assertEquals(setOf(CopyCorners.UNLIT), screen.dim, "the dashboard copy dims the unlit bars")
        val ours = up.copy(ourPage = screen.picture)
        assertEquals(emptySet<String>(), mirrorScreen(ours, clock, status, text).dim, "a page of ours: as sent")
        listOf(true, false).forEach { night ->
            listOf(true, false).forEach { on ->
                val ink = PreviewInk.of(PreviewColours.of(night), 1f, on)
                assertEquals(emptyList<Int>(), offBlend(ink), "night $night, display on $on: the dim share of the ink")
                assertTrue(ink.dim != ink.lit && ink.dim != ink.unlit, "night $night, on $on: a third tone")
            }
        }
        val ink = PreviewInk.of(PreviewColours.of(true), 1f, true)
        val at = box(screen.picture, "battery")
        val pixel = { frame: PreviewFrame, col: Int, row: Int ->
            val pixels = frame.fill(screen.picture, Hud.Canvas.W_PX, Hud.Canvas.H_PX, ink)
            pixels[(at.y + row * cell) * Hud.Canvas.W_PX + at.x + col * cell]
        }
        val frame = PreviewFrame().apply { dim = screen.dim }
        assertEquals(listOf(ink.lit, ink.lit, ink.lit, ink.dim, ink.dim), BAR_CELLS.map { pixel(frame, it, 2) })
        assertEquals(ink.unlit, pixel(frame, BAR_CELLS.last() - 1, 2), "one empty cell between two bars")
        assertEquals(ink.unlit, pixel(frame, BAR_CELLS.last(), 0), "the fifth bar is three rows tall")
        val plain = PreviewFrame()
        assertEquals(ink.lit, pixel(plain, BAR_CELLS[3], 2), "planted: no dim set paints the unlit bars live")
    }

    @Test
    fun `the clock block sits centred in the left part at the R45 height`() {
        val hours = CopyLayout.HOURS.rect
        val minutes = CopyLayout.MINUTES.rect
        assertEquals(left - hours.x - hours.width, hours.x, "centred across the left part")
        val centre = (hours.y + minutes.y + minutes.height) / 2.0
        assertTrue(abs(centre / Hud.Canvas.H_PX - R45_CLOCK_CENTRE) <= 0.005, "R45: 0.482 of the height ($centre)")
        assertFalse(abs(OLD_CLOCK_CENTRE / Hud.Canvas.H_PX - R45_CLOCK_CENTRE) <= 0.005, "planted: the old 0.5")
    }

    @Test
    fun `weather is the cloud and the live temperature bottom left, no source draws the cloud and two dashes`() {
        val picture = copy()
        val cloud = CopyDrawing.glyph(DotText.CLOUD, Hud.Dot.S_PITCH_PX)
        val want = CopyDrawing.beside(cloud, words("12c"), Hud.Dot.S_PITCH_PX * GAP_CELLS)
        assertEquals(lit(want), lit(tile(picture, "weather")), "cloud + 12c")
        val at = box(picture, "weather")
        assertTrue(at.x in R45_MARGIN, "left margin (${at.x})")
        assertTrue(at.y + at.height in R45_BOTTOM, "bottom line (${at.y + at.height})")
        val cold = copy(status = status.copy(temperature = WeatherCell(DotText.CLOUD, "-3c")))
        assertNotEquals(lit(tile(picture, "weather")), lit(tile(cold, "weather")), "the value follows the input")
        val none = tile(copy(status = status.copy(temperature = null)), "weather")
        assertEquals(lit(CopyDrawing.beside(cloud, words("--"), Hud.Dot.S_PITCH_PX * GAP_CELLS)), lit(none))
    }

    @Test
    fun `unread is the bell and the live count bottom right, no source draws the bell and two dashes`() {
        val picture = copy()
        val bell = CopyDrawing.glyph(DotText.BELL, Hud.Dot.S_PITCH_PX)
        val want = CopyDrawing.beside(bell, words("4"), Hud.Dot.S_PITCH_PX * GAP_CELLS)
        assertEquals(lit(want), lit(tile(picture, "unread")), "bell + 4")
        val at = box(picture, "unread")
        assertEquals(left - R45_RIGHT_MARGIN, at.x + at.width, "right-aligned to the right margin")
        val line = box(picture, "weather")
        assertEquals(line.y + line.height / 2, at.y + at.height / 2, "one line with the weather")
        val more = copy(status = status.copy(unread = 12))
        assertNotEquals(lit(tile(picture, "unread")), lit(tile(more, "unread")), "the count follows the input")
        val none = tile(copy(status = status.copy(unread = null)), "unread")
        assertEquals(lit(CopyDrawing.beside(bell, words("--"), Hud.Dot.S_PITCH_PX * GAP_CELLS)), lit(none))
    }

    @Test
    fun `every input changes the copy and no reference example value is drawn for other inputs`() {
        assertEquals(emptyList<String>(), staticFaults(::mirrorCopy))
        val reference = mirrorCopy(up, MirrorClock("Sat 24", "13", "02"), r45Status, text)
        val ours = copy()
        listOf("date", "battery", "weather", "unread", CopyLayout.HOURS.id).forEach { id ->
            assertNotEquals(lit(tile(reference, id)), lit(tile(ours, id)), "$id shows the live value")
        }
    }

    @Test
    fun `planted - a copy that hard-codes the R45 example values is caught`() {
        val example = MirrorClock("Sat 24", "13", "02") to r45Status
        val planted: (GlassesMirror, MirrorClock, MirrorStatus, (Int) -> String) -> GlassesPicture =
            { mirror, _, _, words -> mirrorCopy(mirror, example.first, example.second, words) }
        val faults = staticFaults(planted)
        assertEquals(listOf("time", "date", "battery", "unread", "temperature"), faults, "every input is caught")
    }

    @Test
    fun `planted - a level-blind battery is caught`() {
        val blind = { _: Int -> CopyCorners.batteryTile(100, "G", "--") }
        assertFalse(solidBars(blind(10)) == List(BARS) { it < 1 }, "the oracle sees a level-blind battery")
    }

    /** The inputs whose change leaves the picture of [render] unchanged; empty = every value is live. */
    private fun staticFaults(render: (GlassesMirror, MirrorClock, MirrorStatus, (Int) -> String) -> GlassesPicture) =
        listOf(
            "time" to (clock.copy(hours = "21", minutes = "07") to status),
            "date" to (clock.copy(date = "Fri 20") to status),
            "battery" to (clock to status.copy(battery = 5)),
            "unread" to (clock to status.copy(unread = 31)),
            "temperature" to (clock to status.copy(temperature = WeatherCell(DotText.CLOUD, "30c"))),
        ).filter { (_, input) ->
            val before = render(up, clock, status, text)
            val after = render(up, input.first, input.second, text)
            before.layout.images.all { lit(before.images.getValue(it.id)) == lit(after.images.getValue(it.id)) }
        }.map { it.first }

    /** Per bar of a battery layer: solid (every cell of the bar lit; the fifth bar has only the middle three rows). */
    private fun solidBars(tile: PageImage): List<Boolean> = List(BARS) { bar -> barPixels(tile, bar).all { it } }

    /** The pixels of bar [bar] (0..4) of a battery layer: one cell wide at the columns [BAR_CELLS]. */
    private fun barPixels(
        tile: PageImage,
        bar: Int,
    ): List<Boolean> {
        val x0 = BAR_CELLS[bar] * cell
        val rows = if (bar == BARS - 1) cell until tile.height - cell else 0 until tile.height
        return rows.flatMap { y -> (x0 until x0 + cell).map { tile.isLit(it, y) } }
    }

    /** The channels (16, 8, 0) where [PreviewInk.dim] is more than one step off the dim share of the ink. */
    private fun offBlend(ink: PreviewInk): List<Int> =
        listOf(16, 8, 0).filter { shift ->
            val channel = { colour: Int -> (colour ushr shift) and 0xFF }
            val want = channel(ink.lit) * DIM_SHARE + channel(ink.unlit) * (1 - DIM_SHARE)
            abs(channel(ink.dim) - want) > 1.0
        }

    private val cell = Hud.Dot.S_PITCH_PX

    private companion object {
        private const val BARS = 5
        private const val G_COLS = 5
        private const val GAP_G = 4
        private const val GAP_CELLS = 4
        private val BAR_CELLS = listOf(7, 9, 11, 13, 15)

        /** `color.hud.dim` over `color.hud.fg` (green, the HUD has no other channel): one half. */
        private val DIM_SHARE = (Color.Hud.DIM shr 8 and 0xFF).toDouble() / (Color.Hud.FG shr 8 and 0xFF)

        /**
         * R45 measured cell by cell on the card (771 x 1056 px; one cell 6.4 px = the date's cell): the battery at 3 of
         * 5, its dark cells (the `G` and three bars) and its light grey cells (two bars, the fifth three rows tall).
         */
        private val R45_LIT =
            listOf(
                ".###...#.#.#....",
                "#......#.#.#....",
                "#..##..#.#.#....",
                "#...#..#.#.#....",
                ".###...#.#.#....",
            )
        private val R45_UNLIT =
            listOf(
                ".............#..",
                ".............#.#",
                ".............#.#",
                ".............#.#",
                ".............#..",
            )

        /** R45 measured, mapped to lens px: the left ink 15-17, the right margin 15, the top 20, the bottom 268. */
        private val R45_MARGIN = 15..17
        private const val R45_RIGHT_MARGIN = 16
        private val R45_TOP = 19..21
        private val R45_BOTTOM = 267..269
        private const val R45_CLOCK_CENTRE = 0.482
        private const val OLD_CLOCK_CENTRE = 144.0
    }
}
