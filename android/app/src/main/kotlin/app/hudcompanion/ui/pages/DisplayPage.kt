// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm
import app.hudcompanion.shell.kit.SettingsSection
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.HeadUpModel
import app.hudcompanion.state.QuickRowInputs
import app.hudcompanion.ui.PageId

/**
 * Settings > Display, a sub-page (frame F2 of the design settings sub-pages, R17 `Dashboard`): the Dashboard widget
 * switch (`glasses.widget_experiment`, alone in its card), then under General: Auto brightness (the switch that used to
 * sit on the Settings root, written through the glasses like the Home tile), Screen position (opens the existing
 * Position page, which the Home tile opens too), HeadUp display (the head-up switch the glasses reported, On or Off,
 * opens the HeadUp page; disabled until the glasses reported it) and the Brightness scale value row
 * (`glasses.brightness_max`, a sheet with its stops).
 */
internal object DisplayPage {
    /** `glasses.brightness_max`: the firmware level the slider's 100 % stands for; the stops are its named scales. */
    internal val BRIGHTNESS_SCALE =
        NumberSetting(SettingKeys.BRIGHTNESS_MAX, R.string.app_brightness_scale, NumberStops.BRIGHTNESS_SCALE) { _, v ->
            v.toString()
        }

    fun build(
        context: Context,
        style: KitStyle,
        back: () -> Unit,
        open: (PageId) -> Unit,
    ): PageFrame {
        val sheet = OpenSheet()
        val frame = PageFrame(context, style, context.getString(R.string.app_settings_display), back)
        frame.addSettings(sections(context, style, sheet, open))
        frame.doOnDetach { sheet.close() } // a sheet never outlives its page
        return frame
    }

    /** The sections of the page, as data. */
    internal fun sections(
        context: Context,
        style: KitStyle,
        sheet: OpenSheet,
        open: (PageId) -> Unit,
    ): List<SettingsSection> {
        val store = settingsStore(context)
        val widget = context.getString(R.string.app_display_widget)
        val title = context.getString(R.string.app_position_title)
        val position = chevronRow(context, style, title) { open(PageId.POSITION) }
        val headUp = headUpRow(context, style) { open(PageId.HEADUP) }
        return listOf(
            SettingsSection(listOf(keySwitchRow(context, style, SettingKeys.WIDGET_EXPERIMENT, widget))),
            SettingsSection(
                listOf(
                    autoBrightnessRow(context, style, store),
                    position,
                    headUp,
                    numberRow(context, style, BRIGHTNESS_SCALE, sheet),
                ),
                header = context.getString(R.string.app_display_general),
            ),
        )
    }

    /** Auto brightness: a switch on the glasses' value, the summary says what each state does. */
    private fun autoBrightnessRow(
        context: Context,
        style: KitStyle,
        store: SettingsStore,
    ): KitSettingRow<Boolean> {
        val summary = { on: Boolean ->
            context.getString(
                if (on) R.string.app_brightness_auto_summary_on else R.string.app_brightness_auto_summary_off,
            )
        }
        val spec =
            KitSettingRowSpec(
                context.getString(R.string.app_brightness_auto),
                autoBrightness(store),
                SettingRowForm.Toggle(summary),
            )
        return KitSettingRow(context, style, spec)
    }

    /**
     * HeadUp display: the value row of the Notifications pattern (On / Off, chevron) over the head-up switch as the
     * HeadUp page reads it ([HeadUpModel.switchState]: what the glasses reported, null until they did, so the row stays
     * disabled); a report moves the row. The row writes nothing, its tap opens the page.
     */
    private fun headUpRow(
        context: Context,
        style: KitStyle,
        onOpen: () -> Unit,
    ): KitSettingRow<Boolean> {
        val word = { on: Boolean ->
            context.getString(if (on) R.string.app_quick_state_on else R.string.app_quick_state_off)
        }
        val model = HeadUpModel()
        val binding =
            SettingBinding.live(read = model::switchState, write = { false }, listen = GlassesControls::listen)
        val title = context.getString(R.string.app_headup_title)
        return KitSettingRow(context, style, KitSettingRowSpec(title, binding, SettingRowForm.Value(word, onOpen)))
    }

    /**
     * The auto flag as the Home quick row reads it: what the glasses reported wins over the stored value. A write
     * goes through [QuickRowInputs.setAuto] (the auto frame through the gate; the value is stored only when it
     * passed), so a refused write leaves the row where it was; a report or a change of the key moves the row.
     */
    internal fun autoBrightness(store: SettingsStore): SettingBinding<Boolean> =
        SettingBinding.live(
            read = { GlassesControls.state.auto ?: store.get(SettingKeys.BRIGHTNESS_AUTO) },
            write = { on -> QuickRowInputs(store).use { it.setAuto(on) } },
            listen = { changed ->
                val stored = store.observe { if (it.name == SettingKeys.BRIGHTNESS_AUTO.name) changed() }
                val reported = GlassesControls.listen(changed)
                AutoCloseable {
                    stored.close()
                    reported.close()
                }
            },
        )
}
