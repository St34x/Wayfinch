// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import app.hudcompanion.R
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.page.PageImage
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.GlassesState
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.weather.Sky
import app.hudcompanion.weather.WeatherReply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The weather corner of the copy (WEATHER-PHONE): the R45 text form (`27c`, whole degrees, a minus sign below zero,
 * `f` for Fahrenheit), the glyph of the condition by day and night in the T1.252 style, and the corner drawing that
 * glyph and text; no answer draws the cloud and `--`.
 */
class WeatherCellTest {
    private val text: (Int) -> String = { id ->
        when (id) {
            R.string.app_home_copy_temperature -> "%1\$dc"
            R.string.app_home_copy_temperature_f -> "%1\$df"
            R.string.app_home_copy_none -> "--"
            R.string.app_home_copy_battery_label -> "G"
            else -> "s$id"
        }
    }

    private fun now(
        tempC: Double,
        wmo: Int,
        day: Boolean = true,
    ) = WeatherReply.Current(tempC, wmo, day, null, null, 1_790_000_000)

    private fun lit(tile: PageImage): List<Pair<Int, Int>> =
        (0 until tile.height).flatMap { y -> (0 until tile.width).filter { tile.isLit(it, y) }.map { it to y } }

    private fun corner(cell: WeatherCell?): PageImage {
        val clock = MirrorClock("Mon 16", "09", "40")
        val up = GlassesMirror(link = GlassesState.G5_CONNECTED)
        val picture: GlassesPicture = mirrorCopy(up, clock, MirrorStatus(90, 4, cell), text)
        return picture.images.getValue("weather")
    }

    @Test
    fun `the temperature reads like R45 - whole degrees, c or f, a minus sign below zero`() {
        assertEquals("27c", weatherCell(now(27.4, 2), metric = true, text)?.text)
        assertEquals("-3c", weatherCell(now(-3.4, 71), metric = true, text)?.text)
        assertEquals("0c", weatherCell(now(-0.4, 3), metric = true, text)?.text)
        assertEquals("81f", weatherCell(now(27.0, 0), metric = false, text)?.text)
        assertEquals("-4f", weatherCell(now(-20.0, 73), metric = false, text)?.text)
        assertNull(weatherCell(null, metric = true, text))
    }

    @Test
    fun `each condition has its glyph, sun and partly cloudy change at night, the rest do not`() {
        assertEquals(WeatherGlyphs.SUN, weatherCell(now(20.0, 0), true, text)?.glyph)
        assertEquals(WeatherGlyphs.MOON, weatherCell(now(20.0, 0, day = false), true, text)?.glyph)
        assertEquals(WeatherGlyphs.PARTLY_DAY, weatherCell(now(20.0, 2), true, text)?.glyph)
        assertEquals(WeatherGlyphs.PARTLY_NIGHT, weatherCell(now(20.0, 2, day = false), true, text)?.glyph)
        assertEquals(DotText.CLOUD, weatherCell(now(20.0, 3), true, text)?.glyph)
        assertEquals(WeatherGlyphs.FOG, weatherCell(now(20.0, 45), true, text)?.glyph)
        val kinds = Sky.entries.map { WeatherGlyphs.of(it, day = true) }
        assertEquals(kinds.size, kinds.toSet().size, "seven different glyphs by day")
        listOf(Sky.CLOUD, Sky.FOG, Sky.RAIN, Sky.SNOW, Sky.THUNDER).forEach {
            assertEquals(WeatherGlyphs.of(it, day = true), WeatherGlyphs.of(it, day = false), "$it has one form")
        }
    }

    @Test
    fun `the glyphs keep the T1252 grid - rectangular rows of dots, the clouds the outline cloud of the copy`() {
        Sky.entries.flatMap { listOf(WeatherGlyphs.of(it, true), WeatherGlyphs.of(it, false)) }.forEach { glyph ->
            val grid = glyph.all { row -> row.length == glyph[0].length && row.all { it == '#' || it == '.' } }
            assertTrue(grid, "$glyph")
        }
        listOf(Sky.RAIN, Sky.SNOW, Sky.THUNDER).forEach {
            val top = WeatherGlyphs.of(it, true).take(DotText.CLOUD.size)
            assertEquals(DotText.CLOUD, top, "$it starts with the cloud")
        }
    }

    @Test
    fun `the corner draws the glyph and the text of the cell, the cloud and two dashes without one`() {
        val sun = WeatherCell(WeatherGlyphs.SUN, "27c")
        val want = CopyDrawing.beside(dots(WeatherGlyphs.SUN), dots(DotText.text("27c")), Space.Hud.M_PX)
        assertEquals(lit(want), lit(corner(sun)))
        val snow = WeatherCell(WeatherGlyphs.of(Sky.SNOW, day = true), "27c")
        assertNotEquals(lit(corner(sun)), lit(corner(snow)), "the glyph is live")
        val none = CopyDrawing.beside(dots(DotText.CLOUD), dots(DotText.text("--")), Space.Hud.M_PX)
        assertEquals(lit(none), lit(corner(null)))
    }

    private fun dots(rows: List<String>) = CopyDrawing.glyph(rows, Hud.Dot.S_PITCH_PX)
}
