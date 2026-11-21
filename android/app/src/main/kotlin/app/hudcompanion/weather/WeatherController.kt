// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import app.hudcompanion.service.ReconnectTimer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

/** What the weather corner shows: the last [current] answer (null: `--`); [denied] = no location permission. */
internal data class WeatherState(
    val current: WeatherReply.Current? = null,
    val denied: Boolean = false,
)

/**
 * The phone side of the weather (WEATHER-PHONE): takes the coarse place ([located]), the glasses connects
 * ([connected]) and the permission refusal ([denied]); asks [source] when [WeatherSchedule] says so and re-arms the
 * refresh tick ([timer], `weather.refresh_minutes` read by [refreshMinutes] at each tick); keeps the answer in [state]
 * and hands it to [onCurrent] (the glasses push). One log line per answer, never a coordinate:
 * `weather: update code=N temp=N` (temperature in whole degrees Celsius) or `weather: unavailable reason=<word>`.
 */
internal class WeatherController(
    private val source: WeatherSource,
    private val timer: ReconnectTimer,
    private val clock: () -> Long,
    private val refreshMinutes: () -> Int,
) {
    private val lock = Any()
    private var schedule = WeatherSchedule { everyMs() }
    private val shown = MutableStateFlow(WeatherState())
    private var point: CoarsePoint? = null
    private var cancelTick: (() -> Unit)? = null

    val state: StateFlow<WeatherState> = shown

    /** The glasses side of each answer (null: nothing to show); set once by the process wiring. */
    @Volatile
    var onCurrent: (WeatherReply.Current?) -> Unit = {}

    /** One log line (the app's log); set once by the process wiring. */
    @Volatile
    var log: (String) -> Unit = {}

    /** A new coarse place from the location code: a request when it is the first one or about 1 km away. */
    fun located(at: CoarsePoint) = ask(at, WeatherTrigger.MOVED)

    /** The glasses connected: a request for the last place, if there is one. */
    fun connected() {
        val at = synchronized(lock) { point } ?: return
        ask(at, WeatherTrigger.CONNECT)
    }

    /** No location permission: no request, no tick, the corner shows `--` (the Settings row asks for it). */
    fun denied() {
        val changed =
            synchronized(lock) {
                cancelTick?.invoke()
                cancelTick = null
                point = null
                schedule = WeatherSchedule { everyMs() } // a grant later starts afresh: its first place is due
                !shown.value.denied
            }
        if (!changed) return
        shown.value = WeatherState(denied = true)
        onCurrent(null)
    }

    private fun ask(
        at: CoarsePoint,
        why: WeatherTrigger,
    ) {
        synchronized(lock) {
            point = at
            if (!schedule.due(clock(), at, why)) return
            cancelTick?.invoke()
            cancelTick = timer.after(everyMs()) { tick() }
        }
        source.request(at, ::answered)
    }

    private fun tick() {
        val at = synchronized(lock) { point } ?: return
        ask(at, WeatherTrigger.TICK)
    }

    private fun answered(reply: WeatherReply) {
        when (reply) {
            is WeatherReply.Current -> {
                log(String.format(Locale.ROOT, UPDATE, reply.wmoCode, reply.tempC.roundToInt()))
                shown.value = WeatherState(reply)
                onCurrent(reply)
            }

            is WeatherReply.Unavailable -> {
                val word = reply.reason.takeIf { REASON.matches(it) } ?: OTHER
                log("weather: unavailable reason=$word")
                if (word == OFFLINE) return // no answer is not "no weather": the corner keeps its value
                shown.value = WeatherState()
                onCurrent(null)
            }
        }
    }

    private fun everyMs(): Long = refreshMinutes().coerceAtLeast(1).toLong() * MS_PER_MINUTE

    private companion object {
        const val MS_PER_MINUTE = 60_000L
        const val UPDATE = "weather: update code=%d temp=%d"
        const val OTHER = "other"

        /** The link's own word for "not asked" (no welcomed connection): logged, the last value stays. */
        const val OFFLINE = "offline"

        /** A server reason is logged only as one plain word (no free text, so never a place). */
        val REASON = Regex("[a-z][a-z0-9_.-]{0,31}")
    }
}
