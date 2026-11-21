// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.content.Context
import android.view.ViewTreeObserver
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.weather.WeatherAsk

/**
 * Settings > Weather and units, a sub-page (frame F6 of the design settings sub-pages, R39 `Unit preference`). Under
 * Weather: the Weather location row WEATHER-PHONE built and the Refresh every value row (`weather.refresh_minutes`, a
 * sheet with its stops), then the credit line `Weather data by Open-Meteo.com`; under Measure units: Metric and
 * Imperial as the two choices of one card, the chosen one with the check (`units.metric`), a tap writing it at once.
 */
internal object WeatherUnitsPage {
    /** `weather.refresh_minutes`: how often the weather is asked for again, in minutes. */
    internal val REFRESH =
        NumberSetting(
            SettingKeys.WEATHER_REFRESH_MINUTES,
            R.string.app_weather_refresh,
            NumberStops.WEATHER_REFRESH_MIN,
            ::minutes,
        )

    private fun minutes(
        context: Context,
        count: Int,
    ): CharSequence = context.getString(R.string.app_minutes, count)

    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
    ): PageFrame {
        val sheet = OpenSheet()
        val frame = PageFrame(context, style, context.getString(R.string.app_settings_weather_units), back)
        frame.addSettings(sections(context, style, settingsStore(context), sheet))
        frame.doOnDetach { sheet.close() } // a sheet never outlives its page
        return frame
    }

    /** The sections of the page, as data. */
    internal fun sections(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
        sheet: OpenSheet,
    ): List<SettingsSection> =
        listOf(
            SettingsSection(
                listOf(locationRow(context, style), numberRow(context, style, REFRESH, sheet)),
                header = context.getString(R.string.app_weather_section),
                footer = context.getString(R.string.app_about_weather),
            ),
            SettingsSection(
                listOf(
                    unitRow(context, style, store, true),
                    unitRow(context, style, store, false),
                ),
                header = context.getString(R.string.app_units_section),
            ),
        )

    /**
     * One choice of the units card: marked while `units.metric` is [metric]; a tap writes that value at once and both
     * rows follow the store. The kit's choice row: [RowTrailing.Check] (the `check` glyph on the chosen row, the
     * place stays empty on the other). The title is the choice's own word (Metric or Imperial).
     */
    private fun unitRow(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
        metric: Boolean,
    ): ListRow {
        val key = SettingKeys.UNITS_METRIC
        val chosen = { store.get(key) == metric }
        val title = context.getString(if (metric) R.string.app_units_metric else R.string.app_units_imperial)
        val row = ListRow(context, style, RowContent(title, trailing = RowTrailing.Check(chosen())))
        row.setOnClickListener {
            store.set(key, metric)
            row.checked = chosen()
        }
        var watch: AutoCloseable? = null
        row.doOnAttach {
            row.checked = chosen()
            watch = store.observe { if (it.name == key.name) row.post { row.checked = chosen() } }
        }
        row.doOnDetach {
            watch?.close()
            watch = null
        }
        return row
    }

    /**
     * WEATHER-PHONE: "Weather location" with the plain explanation of what is sent and to whom, and Allowed / Not
     * allowed; a tap asks for the coarse location in context, or while it is allowed opens the app's page in the
     * system settings to take it away ([WeatherAsk]); the value follows when the window gets its focus back (the
     * system dialog or the system settings closed).
     */
    private fun locationRow(
        context: Context,
        style: KitStyle,
    ): ListRow {
        val granted = { WeatherAsk.granted(context) }
        val word = {
            context.getString(
                if (granted()) R.string.app_settings_weather_allowed else R.string.app_settings_weather_not_allowed,
            )
        }
        val title = context.getString(R.string.app_settings_weather_location)
        val summary = context.getString(R.string.app_settings_weather_location_summary)
        val content = RowContent(title, summary, trailing = RowTrailing.Value(word(), chevron = true))
        val row = ListRow(context, style, content)
        row.setOnClickListener { (context as? Activity)?.let(WeatherAsk::tap) }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (focused) row.value = word() }
        row.doOnAttach { row.viewTreeObserver.addOnWindowFocusChangeListener(focus) }
        row.doOnDetach { row.viewTreeObserver.removeOnWindowFocusChangeListener(focus) }
        return row
    }
}
