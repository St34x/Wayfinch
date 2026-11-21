// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Dialog
import android.content.Context
import androidx.annotation.StringRes
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.KitSettingRowSpec
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetChoices
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.SettingBinding
import app.hudcompanion.shell.kit.SettingRowForm

/**
 * The stops of the number settings (design settings sub-pages section 2, operator 2026-11-17: a number is a value row
 * that opens a bottom sheet with ready stops, never a stepper or a slider). The keys keep their own ranges (R16); a
 * stored value that is no stop is shown as one more row ([rows]), so what the key holds is never hidden.
 */
internal object NumberStops {
    /** `glasses.brightness_max`: the firmware scales named in the key's doc (T1.462). */
    val BRIGHTNESS_SCALE: List<Int> = listOf(SCALE_LOW, SCALE_MID, SCALE_FULL)

    /** `weather.refresh_minutes`, in minutes. */
    val WEATHER_REFRESH_MIN: List<Int> =
        listOf(MIN_10, MIN_15, MIN_30, MIN_60, MIN_120, MIN_240)

    /** `link.connecting_limit_s`, in seconds; 0 is the key's "no limit". */
    val CONNECT_LIMIT_S: List<Int> = listOf(0, SEC_20, SEC_40, SEC_60, SEC_120)

    /** The rows of the sheet for a key holding [current]: the [stops], plus [current] in its place when it is none. */
    fun rows(
        stops: List<Int>,
        current: Int,
    ): List<Int> = if (current in stops) stops else (stops + current).sorted()
}

private const val SCALE_LOW = 42
private const val SCALE_MID = 50
private const val SCALE_FULL = 100
private const val MIN_10 = 10
private const val MIN_15 = 15
private const val MIN_30 = 30
private const val MIN_60 = 60
private const val MIN_120 = 120
private const val MIN_240 = 240
private const val SEC_20 = 20
private const val SEC_40 = 40
private const val SEC_60 = 60
private const val SEC_120 = 120

/** A number row as data: the [key] it reads and writes, the row's name, its [stops] and the words of a value. */
internal class NumberSetting(
    val key: SettingKey<Int>,
    @StringRes val title: Int,
    val stops: List<Int>,
    val word: (Context, Int) -> CharSequence,
)

/** The one sheet a page has open: a new one closes the old, and the page closes it when it goes away. */
internal class OpenSheet {
    private var dialog: Dialog? = null

    fun show(sheet: Dialog) {
        close()
        dialog = sheet
        sheet.show()
    }

    fun close() {
        dialog?.dismiss()
        dialog = null
    }
}

/**
 * A number row (design 3.4 variant A): the title and the value with a chevron; a tap opens a [KitSheet] titled with
 * the row's name, one row per stop with the current value checked, and a tap on a stop writes the key at once and
 * closes the sheet (the row follows the key). The scrim, a swipe and Back close the sheet and write nothing. The key
 * lives in the app's one settings store ([settingsStore]), like every page's other rows.
 */
internal fun numberRow(
    context: Context,
    style: KitStyle,
    setting: NumberSetting,
    sheet: OpenSheet,
): ListRow {
    val store = settingsStore(context)
    val binding = SettingBinding.ofKey(store, setting.key)
    val words = { value: Int -> setting.word(context, value) }
    val open = {
        val now = store.get(setting.key)
        val shown = NumberStops.rows(setting.stops, now)
        val choices = KitSheetChoices(shown.map(words), shown.indexOf(now)) { binding.write(shown[it]) }
        sheet.show(KitSheet(context, style, KitSheetSpec(context.getString(setting.title), choices = choices)))
    }
    return KitSettingRow(
        context,
        style,
        KitSettingRowSpec(context.getString(setting.title), binding, SettingRowForm.Value(words, open)),
    )
}
