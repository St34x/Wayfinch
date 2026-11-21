// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A place rounded to [DECIMALS] decimals (about 1 km), the only form a position leaves the location code in
 * (WEATHER-PHONE; research `weather-api-options.md`: the phone sends rounded coordinates to our server, never to a
 * third party). Only [of] builds one, so no wider value can reach the server request; [toString] never shows the place.
 */
internal class CoarsePoint private constructor(
    val lat: Double,
    val lon: Double,
) {
    /** The great-circle distance to [other] in km (haversine on the mean earth radius). */
    fun km(other: CoarsePoint): Double {
        val dLat = Math.toRadians(other.lat - lat)
        val dLon = Math.toRadians(other.lon - lon)
        val across = cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat))
        val h = sin(dLat / 2) * sin(dLat / 2) + across * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_KM * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    override fun toString(): String = "CoarsePoint"

    companion object {
        /** Decimals kept: 2 = about 1.1 km of latitude (the operator's decision 2026-11-16). */
        const val DECIMALS = 2

        private const val EARTH_KM = 6_371.0
        private const val MAX_LAT = 90.0
        private const val MAX_LON = 180.0

        /** [lat] / [lon] in degrees rounded half up to [DECIMALS] decimals; null for a value that is no place. */
        fun of(
            lat: Double,
            lon: Double,
        ): CoarsePoint? {
            val real = lat.isFinite() && lon.isFinite() && lat in -MAX_LAT..MAX_LAT && lon in -MAX_LON..MAX_LON
            return if (real) CoarsePoint(round(lat), round(lon)) else null
        }

        private fun round(degrees: Double): Double =
            BigDecimal.valueOf(degrees).setScale(DECIMALS, RoundingMode.HALF_UP).toDouble()
    }
}
