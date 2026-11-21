// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.core.settings.Clock24h
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.core.settings.WidgetEmptyMode

/**
 * What the dashboard-widget experiment reads from the app settings at the start of a run (T1.457, spec widget-v1
 * section 7): [on] = `glasses.widget_experiment` (default ON), and for the settings frame the clock of
 * `display.clock_24h` ([twelveHour]; SYSTEM follows the phone) and `units.metric` ([metric], default Celsius);
 * [emptyMode] = `widget.empty_mode`, what goes out while the app's entry list is empty (default: hide the widget).
 * WEATHER-PHONE: [weather] = `weather.glasses` (default ON): OFF = no weather frame is sent.
 */
@Suppress("LongParameterList") // reason: one value per setting key the run reads, each with its default
public class WidgetChoice(
    public val on: Boolean,
    public val twelveHour: Boolean,
    public val metric: Boolean,
    public val emptyMode: WidgetEmptyMode = WidgetEmptyMode.HIDE,
    public val weather: Boolean = true,
) {
    public companion object {
        /** The key defaults on a phone set to 24 h: ON, 24 h, Celsius, hide when empty. */
        public val DEFAULT: WidgetChoice = WidgetChoice(on = true, twelveHour = false, metric = true)

        /** The five keys of [store]; [phone24h] is the phone's own 24-hour setting, read only for SYSTEM. */
        public fun of(
            store: SettingsStore,
            phone24h: () -> Boolean,
        ): WidgetChoice {
            val twelveHour =
                when (store.get(SettingKeys.CLOCK_24H)) {
                    Clock24h.SYSTEM -> !phone24h()
                    Clock24h.ON -> false
                    Clock24h.OFF -> true
                }
            val on = store.get(SettingKeys.WIDGET_EXPERIMENT)
            val empty = store.get(SettingKeys.WIDGET_EMPTY_MODE)
            val metric = store.get(SettingKeys.UNITS_METRIC)
            return WidgetChoice(on, twelveHour, metric, empty, store.get(SettingKeys.WEATHER_GLASSES))
        }
    }
}
