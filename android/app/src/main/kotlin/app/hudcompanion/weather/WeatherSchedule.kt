// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

/** Why a weather request is asked for. */
internal enum class WeatherTrigger { CONNECT, MOVED, TICK }

/**
 * When a weather request is due (WEATHER-PHONE, Lead 2026-11-16): on every glasses connect, on a move of more than
 * [MOVE_KM] from the place of the last request (the first place too), and on the refresh tick once [everyMs] passed
 * since the last request (`weather.refresh_minutes`, read at each tick). Pure: the caller passes the clock.
 */
internal class WeatherSchedule(
    private val everyMs: () -> Long,
) {
    private var lastAt: Long? = null
    private var lastPoint: CoarsePoint? = null

    /** True when a request for [point] at [now] is due for [why]; a due request is recorded as made. */
    fun due(
        now: Long,
        point: CoarsePoint,
        why: WeatherTrigger,
    ): Boolean {
        val at = lastAt
        val was = lastPoint
        val due =
            when (why) {
                WeatherTrigger.CONNECT -> true
                WeatherTrigger.MOVED -> was == null || point.km(was) > MOVE_KM
                WeatherTrigger.TICK -> at == null || now - at >= everyMs()
            }
        if (due) {
            lastAt = now
            lastPoint = point
        }
        return due
    }

    companion object {
        /** The "about 1 km" of the Lead's order: the rounding step of [CoarsePoint] (0.01 degree of latitude). */
        const val MOVE_KM = 1.0
    }
}
