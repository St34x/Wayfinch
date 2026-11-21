// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

/**
 * One answer of our server to a weather request, in the fields of the interface contract (WEATHER-PHONE, Lead
 * 2026-11-16): `weather.current` {temp_c, wmo_code, is_day, min_c|null, max_c|null, fetched_at} or
 * `weather.unavailable` {reason}. [Current.fetchedAt] is epoch seconds (open-g2-hub `hub/weather.py:111`, the same
 * field name).
 */
internal sealed interface WeatherReply {
    data class Current(
        val tempC: Double,
        val wmoCode: Int,
        val isDay: Boolean,
        val minC: Double?,
        val maxC: Double?,
        val fetchedAt: Long,
    ) : WeatherReply

    data class Unavailable(
        val reason: String,
    ) : WeatherReply
}

/**
 * The port to our server: `weather.request` {lat, lon} with a [CoarsePoint] (2 decimals), answered once through
 * [reply] (main thread in the app: [LinkWeatherSource]). Our server asks Open-Meteo; the phone never contacts a third
 * party (operator 2026-11-16).
 */
internal fun interface WeatherSource {
    fun request(
        point: CoarsePoint,
        reply: (WeatherReply) -> Unit,
    )
}
