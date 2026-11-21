// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

/**
 * One weather value for the vendor dashboard's left panel (WEATHER-PHONE): [celsius] whole degrees Celsius, [type]
 * the vendor WeatherType icon id 0..16 (research `weather-glasses-frame.md`), [updateMs] the phone's clock when the
 * value was handed over, epoch ms (the references send "now"; the server's fetch time stays with the app's own
 * staleness). The unit the glasses show comes from `units.metric` ([WidgetChoice.metric]).
 */
public data class DashWeather(
    public val celsius: Int,
    public val type: Int,
    public val updateMs: Long,
)

/**
 * The app's latest weather for the glasses (WEATHER-PHONE): the app [publish]es each answer of our server; the widget
 * run of the connected adapter sends it with the connect sequence and again on each change ([WidgetLink] listens).
 * Null = nothing to send (no reference has a clear frame: the glasses keep their last value).
 */
public object DashboardWeather {
    private val guard = FrameGuard()

    @Volatile
    public var latest: DashWeather? = null
        private set

    /** The widget run's ear (one adapter at a time, like the driver's inbound sink). */
    @Volatile
    internal var changed: (() -> Unit)? = null

    /**
     * True when the frame gate admits the weather frame of [value] in both units: the temperature -100..100, the icon
     * id 0..16, the update time 0..[WidgetFrames.MAX_UPDATE_MS]. [publish] keeps any other value out of the run, so
     * the gate never has to deny a frame of ours.
     */
    public fun admits(value: DashWeather): Boolean =
        listOf(WidgetFrames.CELSIUS, WidgetFrames.FAHRENHEIT).all {
            guard.decide(WidgetFrames.DASHBOARD, WidgetFrames.weather(0, value, it)).allowed
        }

    /** A new value from the app; the run hears only a real change, and never a value the gate would refuse. */
    public fun publish(value: DashWeather?) {
        if (value == latest || (value != null && !admits(value))) return
        latest = value
        if (value != null) changed?.invoke()
    }
}
