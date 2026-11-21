// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.weather.Sky
import app.hudcompanion.weather.WeatherCodes
import app.hudcompanion.weather.WeatherProcess
import app.hudcompanion.weather.WeatherReply
import java.util.Locale

/** The weather corner of the copy (WEATHER-PHONE): the [glyph] cell rows and the [text] (`27c`, `-3c`, `81f`). */
internal data class WeatherCell(
    val glyph: List<String>,
    val text: String,
)

/**
 * The cell of [now] (null: no value, the corner draws the cloud and `--`): the glyph of its WMO code and day / night,
 * the temperature in whole degrees of the unit [metric] picks (`units.metric`) with the R45 format (`27c`, a minus sign
 * below zero); [text] resolves a string resource.
 */
internal fun weatherCell(
    now: WeatherReply.Current?,
    metric: Boolean,
    text: (Int) -> String,
): WeatherCell? {
    now ?: return null
    val format = text(if (metric) R.string.app_home_copy_temperature else R.string.app_home_copy_temperature_f)
    val degrees = WeatherCodes.degrees(now.tempC, metric)
    val glyph = WeatherGlyphs.of(WeatherCodes.sky(now.wmoCode), now.isDay)
    return WeatherCell(glyph, String.format(Locale.ROOT, format, degrees))
}

/**
 * Home's weather corner now (WEATHER-PHONE; the shell binds it to `HomePage.weather`): starts the process's weather
 * once ([WeatherProcess.start]: the place updates while the permission is granted) and reads its last answer in the
 * unit of `units.metric`; null = no answer, no permission or no server weather yet.
 */
internal fun homeWeather(context: Context): WeatherCell? {
    val controller = WeatherProcess.start(context)
    val now = controller.state.value.current
    val metric = SettingsStore(PrefsSettingsStorage(context), SettingsLog {}).get(SettingKeys.UNITS_METRIC)
    return weatherCell(now, metric) { context.getString(it) }
}

/**
 * The weather glyphs of the copy (WEATHER-PHONE), in the project's own T1.252 dot-matrix set (`dotmatrix.glyphs.json`,
 * icons `sun`, `moon`, `fog`, `rain`, `snow`, `storm`), the clouds in the outline form [DotText.CLOUD] uses (R45
 * draws an outline cloud). New in the same style: partly cloudy by day (R45's own glyph: the outline cloud with a sun
 * arc at its top right) and by night (the same cloud with the set's moon crescent). The other kinds have one form (the
 * set has no night variant of them). No vendor bitmap or asset is read.
 */
internal object WeatherGlyphs {
    /** The glyph of [sky] by day ([day]) or by night. */
    fun of(
        sky: Sky,
        day: Boolean,
    ): List<String> =
        when (sky) {
            Sky.SUN -> if (day) SUN else MOON
            Sky.PARTLY -> if (day) PARTLY_DAY else PARTLY_NIGHT
            Sky.CLOUD -> DotText.CLOUD
            Sky.FOG -> FOG
            Sky.RAIN -> DotText.CLOUD + RAIN_DROPS
            Sky.SNOW -> DotText.CLOUD + SNOW_FLAKES
            Sky.THUNDER -> DotText.CLOUD + BOLT
        }

    /** T1.252 `sun`, verbatim (9 x 9). */
    val SUN: List<String> =
        listOf(
            "....#....",
            ".#.....#.",
            "...###...",
            "..#####..",
            "#.#####.#",
            "..#####..",
            "...###...",
            ".#.....#.",
            "....#....",
        )

    /** T1.252 `moon`, verbatim (7 x 8). */
    val MOON: List<String> =
        listOf("...###.", "..##...", ".##....", ".##....", ".##....", ".##....", "..##..#", "...####")

    /** T1.252 `fog`, verbatim (11 x 5). */
    val FOG: List<String> = listOf(".#########.", "...........", "#########..", "...........", ".#########.")

    /** New: the outline cloud with a sun arc behind its top right (R45), 12 x 7. */
    val PARTLY_DAY: List<String> =
        listOf(
            "........###.",
            ".......#...#",
            "...####....#",
            ".##....###.#",
            "#.........#.",
            "#.........#.",
            ".#########..",
        )

    /** New: the outline cloud with a moon crescent behind its top right, 12 x 7. */
    val PARTLY_NIGHT: List<String> =
        listOf(
            ".........##.",
            "........#...",
            "...####.#...",
            ".##....###..",
            "#.........#.",
            "#.........#.",
            ".#########..",
        )

    /** T1.252 `rain` below its cloud: a blank row and the two rows of drops, verbatim. */
    private val RAIN_DROPS = listOf("...........", "..#..#..#..", ".#..#..#...")

    /** T1.252 `snow` below its cloud, verbatim. */
    private val SNOW_FLAKES = listOf("...........", ".#...#...#.", "...#...#...")

    /** T1.252 `storm` below its cloud: the bolt, verbatim. */
    private val BOLT = listOf("....###....", ".....##....", "....#......")
}
