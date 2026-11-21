// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import kotlin.math.roundToInt

/** The phone's weather glyph kinds (WEATHER-PHONE): the T1.252 dot set plus partly cloudy. */
internal enum class Sky { SUN, PARTLY, CLOUD, FOG, RAIN, SNOW, THUNDER }

/**
 * The WMO weather code of Open-Meteo read two ways, after the reference tables named below:
 * [sky] for the phone's glyph (the groups of Faceclaw `app/native/weather.ts:729-760`, code 1 as open-g2-hub: sunny)
 * and [firmwareType] for the glasses' WeatherType icon id (open-g2-hub `hub/weather.py:21-28`, `:76-77`, verbatim).
 */
internal object WeatherCodes {
    /** The glyph kind of [wmo]; a code outside the WMO table draws the cloud (R45's weather glyph). */
    fun sky(wmo: Int): Sky = SKY[wmo] ?: Sky.CLOUD

    /** The vendor WeatherType 0..16 of [wmo]: the reference table, 0 outside it, SUNNY at night = 16 NIGHT. */
    fun firmwareType(
        wmo: Int,
        isDay: Boolean,
    ): Int {
        val type = FIRMWARE[wmo] ?: UNKNOWN
        return if (type == SUNNY && !isDay) NIGHT else type
    }

    /** [tempC] in whole degrees: Celsius when [metric], else Fahrenheit; rounded half up (open-g2-hub `round`). */
    fun degrees(
        tempC: Double,
        metric: Boolean,
    ): Int = (if (metric) tempC else tempC * F_SCALE + F_ZERO).roundToInt()

    private const val UNKNOWN = 0
    private const val SUNNY = 1
    private const val NIGHT = 16
    private const val F_SCALE = 9.0 / 5.0
    private const val F_ZERO = 32.0

    private fun codes(
        kind: Sky,
        vararg wmo: Int,
    ): List<Pair<Int, Sky>> = wmo.map { it to kind }

    @Suppress("MagicNumber") // reason: the WMO code table of Open-Meteo
    private val SKY: Map<Int, Sky> =
        (
            codes(Sky.SUN, 0, 1) + codes(Sky.PARTLY, 2) + codes(Sky.CLOUD, 3) + codes(Sky.FOG, 45, 48) +
                codes(Sky.RAIN, 51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82) +
                codes(Sky.SNOW, 71, 73, 75, 77, 85, 86) + codes(Sky.THUNDER, 95, 96, 99)
        ).toMap()

    /** open-g2-hub `_WMO`: WMO code -> WeatherType (1 SUNNY, 2 CLOUDS, 3 DRIZZLE, 4 HEAVY_DRIZZLE, 5 RAIN, ...). */
    @Suppress("MagicNumber") // the numbers are the two code tables of the reference
    private val FIRMWARE: Map<Int, Int> =
        (
            ids(1, 0, 1) + ids(2, 2, 3) + ids(11, 45, 48) + ids(3, 51, 53) + ids(4, 55) + ids(15, 56, 57, 66, 67) +
                ids(5, 61, 63, 80, 81) + ids(6, 65, 82) + ids(9, 71, 73, 75, 77, 85, 86) + ids(7, 95, 96, 99)
        ).toMap()

    private fun ids(
        type: Int,
        vararg wmo: Int,
    ): List<Pair<Int, Int>> = wmo.map { it to type }
}
