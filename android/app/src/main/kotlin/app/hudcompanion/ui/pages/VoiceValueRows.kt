// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.View
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetChoices
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.uitokens.generated.Opacity

/**
 * The number rows of the Voice page and the two cards that hold them (no `-` / `+` stepper anywhere, operator
 * 2026-11-17; settings design F4 / F5, 3.4 A): each is a kit [ListRow] with a value and a chevron (`20 s >`, or
 * `Never`) and a tap opens the kit's bottom sheet with the values of its [StepSetting], the stored one marked; a pick
 * writes the key at once and draws the row again. A row of the window card is live only while its mode is: the other
 * is drawn dimmed (the kit's disabled 38 %) and takes no tap.
 */
internal class VoiceValueRows(
    private val context: Context,
    private val style: KitStyle,
    private val store: SettingsStore,
) {
    private var sheet: KitSheet? = null

    /** The Even AI window card: [keep] (the continue switch), the two waits, then [beat]; [keep] re-draws the waits. */
    fun windowCard(
        keep: ListRow,
        beat: ListRow,
    ): Card {
        val card = Card(context, style)
        val own = keep.onChange
        keep.onChange = { on ->
            own?.invoke(on)
            fillWindow(card, keep, beat)
        }
        fillWindow(card, keep, beat)
        return card
    }

    private fun fillWindow(
        card: Card,
        keep: ListRow,
        beat: ListRow,
    ) {
        val again = { fillWindow(card, keep, beat) }
        val continuing = store.get(SettingKeys.VOICE_CONTINUE_AFTER_REPLY)
        card.removeAllViews()
        card.addRow(keep)
        card.addRow(
            row(R.string.app_voice_follow_up, VoiceModel.FOLLOW_UP, VoiceModel.followUpActive(continuing), again),
        )
        card.addRow(
            row(R.string.app_voice_reply_hold, VoiceModel.REPLY_HOLD, VoiceModel.replyHoldActive(continuing), again),
        )
        card.addRow(beat)
    }

    /** The speech recognition card: the one row `Wait for the speech key`. */
    fun speechCard(): Card = Card(context, style).also { fillSpeech(it) }

    private fun fillSpeech(card: Card) {
        card.removeAllViews()
        card.addRow(row(R.string.app_voice_key_wait, VoiceModel.KEY_WAIT, true) { fillSpeech(card) })
    }

    /** A value row of [setting] titled [title]; [live] false draws it dimmed and dead; [changed] runs after a pick. */
    private fun row(
        title: Int,
        setting: StepSetting,
        live: Boolean,
        changed: () -> Unit,
    ): ListRow {
        val name = context.getString(title)
        val value = RowTrailing.Value(label(setting, store.get(setting.key)), chevron = true)
        val row = ListRow(context, style, RowContent(name, trailing = value))
        row.setOnClickListener { open(name, setting, changed) }
        dim(row, live, live)
        return row
    }

    private fun label(
        setting: StepSetting,
        stored: Int,
    ): String =
        if (setting.isNever(stored)) {
            context.getString(R.string.app_voice_never)
        } else {
            context.getString(R.string.app_voice_seconds, setting.seconds(stored))
        }

    private fun open(
        name: String,
        setting: StepSetting,
        changed: () -> Unit,
    ) {
        val stored = store.get(setting.key)
        val stops = setting.choices(stored)
        val onPick = { index: Int ->
            sheet = null
            setting.write(store, stops[index])
            changed()
        }
        val labels = stops.map { label(setting, it) }
        val choices = KitSheetChoices(labels, stops.indexOf(stored).takeIf { it >= 0 }, onPick)
        sheet = KitSheet(context, style, KitSheetSpec(name, choices = choices)).also { it.show() }
    }

    /** A sheet never outlives its page. */
    fun close() {
        sheet?.dismiss()
        sheet = null
    }

    companion object {
        private const val PERCENT = 100f

        /**
         * [view] at the kit's disabled opacity unless [bright], and taking taps only while [enabled]: a row that is
         * dead is also dim; a row that is dim but alive (a language switched off) can still be tapped back on.
         */
        fun dim(
            view: View,
            enabled: Boolean,
            bright: Boolean,
        ) {
            view.isEnabled = enabled
            val shade = Opacity.Phone.DISABLED_PERCENT / PERCENT // ui-literal-ok: the kit's disabled 38 %
            view.alpha = if (bright) 1f else shade
        }
    }
}
