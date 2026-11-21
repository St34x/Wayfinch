// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import android.content.Context
import android.os.SystemClock
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.gate.DashWeather
import app.hudcompanion.glasses.gate.DashboardWeather
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.service.GlassesLines
import app.hudcompanion.service.ScopeTimer
import app.hudcompanion.settings.PrefsSettingsStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The one weather controller of the process (WEATHER-PHONE): built on the first [start] (Home's render, the glasses
 * controller's build), fed by [CoarseLocator] while the permission is granted ([WeatherController.denied] while it is
 * not), asked again on every glasses connect ([follow]); its answers go to Home ([state]), to the glasses
 * ([DashboardWeather]) and one line each to the app's log ([GlassesLines], `glasses-log.jsonl`). The server port is
 * [LinkWeatherSource] (the link's weather lane); a test may set [source] before the first [start].
 */
internal object WeatherProcess {
    @Volatile
    var source: WeatherSource? = null

    private var controller: WeatherController? = null
    private var locator: CoarseLocator? = null
    private val idle = MutableStateFlow(WeatherState())

    /** What the weather corner shows now. */
    val state: StateFlow<WeatherState> get() = controller?.state ?: idle

    /** Builds the controller once, then starts the place updates or marks the permission refused (main thread). */
    @Synchronized
    fun start(context: Context): WeatherController {
        val app = context.applicationContext
        val weather = controller ?: build(app).also { controller = it }
        val place = locator ?: CoarseLocator(app, weather::located).also { locator = it }
        if (!place.start()) {
            place.stop()
            weather.denied()
        }
        return weather
    }

    /** The app left the screen: the place listener goes (security review I-6); the last place and the ticks stay. */
    @Synchronized
    fun stop() {
        locator?.stop()
    }

    /** The app is on the screen again: the place updates come back when the weather was started before. */
    @Synchronized
    fun resume() {
        if (controller != null) locator?.start()
    }

    /** A request on every move of [states] into CONNECTED (the glasses controller's state, collected in [scope]). */
    fun follow(
        context: Context,
        scope: CoroutineScope,
        states: Flow<GlassesTextState>,
    ) {
        val weather = start(context)
        scope.launch {
            states.distinctUntilChanged().collect { if (it == GlassesTextState.CONNECTED) weather.connected() }
        }
    }

    /**
     * The glasses' value of [now]: whole degrees Celsius, the vendor icon id and [nowMs], the phone's clock, as the
     * update time (the references send "now"; the server's `fetched_at` stays with the app's staleness, not the frame).
     */
    fun forGlasses(
        now: WeatherReply.Current,
        nowMs: Long = System.currentTimeMillis(),
    ): DashWeather = DashWeather(now.tempC.roundToInt(), WeatherCodes.firmwareType(now.wmoCode, now.isDay), nowMs)

    private fun build(app: Context): WeatherController {
        val store = SettingsStore(PrefsSettingsStorage(app), SettingsLog {})
        val lines = GlassesLines()
        // T1.339 A8: app main never names the link owner; the build type's WeatherLinks does (release: none)
        val server = source ?: LinkWeatherSource(WeatherLinks.of(app))
        val weather =
            WeatherController(
                source = server,
                timer = ScopeTimer(CoroutineScope(SupervisorJob() + Dispatchers.Main)),
                clock = SystemClock::elapsedRealtime,
                refreshMinutes = { store.get(SettingKeys.WEATHER_REFRESH_MINUTES) },
            )
        weather.log = lines::line
        weather.onCurrent = { current -> DashboardWeather.publish(current?.let { forGlasses(it) }) }
        return weather
    }
}
