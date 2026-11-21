// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.ui.PageId
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

/**
 * Settings > Voice (I-15, I-15b v4, design `voice-filler-words.md` frame 1), a sub-page (back button, no bottom bar):
 * the first card is ONE row `Filler words` with its value (`Off`, `On · 3 languages`, `On · 1 language`, `On · no
 * language`) and a chevron, a tap opens the sub-page Filler words ([VoiceFillerWordsPage]); then the Even AI window
 * (keep listening after an answer, the silence wait, the reading time, the keep-alive) and the speech key wait: the
 * waits are value rows with a bottom sheet, never a stepper ([VoiceValueRows]). Every row reads its key when the page
 * is built and writes it at once; the filler value is read again whenever the page comes back in front.
 */
internal object VoicePage {
    /** What every row of this page needs to be built and to write its key. */
    private class Kit(
        val context: Context,
        val style: KitStyle,
        val store: SettingsStore,
    )

    /** A switch row: its title, the summary lines of its two states and the Boolean key it writes. */
    private class Toggle(
        val title: Int,
        val on: Int,
        val off: Int,
        val key: SettingKey<Boolean>,
    )

    fun build(
        context: Context,
        style: KitStyle,
        open: (PageId) -> Unit,
        back: () -> Unit,
    ): PageFrame {
        val kit = Kit(context, style, SettingsStore(PrefsSettingsStorage(context), SettingsLog {}))
        FillerRoster.migrate(kit.store) // the v4 first-start seeding, before a list is read
        val frame = PageFrame(context, style, context.getString(R.string.app_voice_title), back)
        val numbers = VoiceValueRows(context, style, kit.store)
        val filler = Card(context, style)
        var shown: String? = null
        val refresh = {
            val now = fillerValue(kit)
            if (now != shown) {
                shown = now
                filler.removeAllViews()
                filler.addRow(fillerRow(kit, now, open))
            }
        }
        refresh()
        frame.addBlock(filler)
        // the page is kept while the sub-page is in front: its value is read again when it is laid out again
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
        frame.addSection(context.getString(R.string.app_voice_window_header))
        frame.addBlock(numbers.windowCard(continueRow(kit), beatRow(kit)))
        frame.addSection(context.getString(R.string.app_voice_stt_header))
        frame.addBlock(numbers.speechCard())
        frame.doOnDetach { numbers.close() } // a sheet never outlives its page
        return frame
    }

    /** The row `Filler words`: its value and a chevron; a tap opens the sub-page. */
    private fun fillerRow(
        kit: Kit,
        value: String,
        open: (PageId) -> Unit,
    ): ListRow {
        val title = kit.context.getString(R.string.app_voice_filler_row)
        val trailing = RowTrailing.Value(value, chevron = true)
        val row = ListRow(kit.context, kit.style, RowContent(title, trailing = trailing))
        row.setOnClickListener { open(PageId.FILLER_WORDS) }
        return row
    }

    /** `Off` with the filter off, else `On` with the count of the switched-on languages of the roster. */
    private fun fillerValue(kit: Kit): String {
        val context = kit.context
        val on = FillerLanguagesModel.onCount(kit.store)
        return when {
            !kit.store.get(SettingKeys.VOICE_FILTER_FILLERS) -> context.getString(R.string.app_voice_filler_value_off)
            on == 0 -> context.getString(R.string.app_voice_filler_value_none)
            else -> context.resources.getQuantityString(R.plurals.app_voice_filler_value_on, on, on)
        }
    }

    /** A switch row on [spec]: its summary line follows the state, a tap writes the key. */
    private fun switchRow(
        kit: Kit,
        spec: Toggle,
    ): ListRow {
        val summary = { on: Boolean -> kit.context.getString(if (on) spec.on else spec.off) }
        val write: (Boolean) -> Unit = { on -> kit.store.set(spec.key, on) }
        val title = kit.context.getString(spec.title)
        val trailing = RowSwitch(kit.store.get(spec.key), write, summary)
        return ListRow(kit.context, kit.style, RowContent(title, trailing = trailing))
    }

    private fun continueRow(kit: Kit): ListRow =
        switchRow(
            kit,
            Toggle(
                R.string.app_voice_continue,
                R.string.app_voice_continue_on,
                R.string.app_voice_continue_off,
                SettingKeys.VOICE_CONTINUE_AFTER_REPLY,
            ),
        )

    private fun beatRow(kit: Kit): ListRow =
        switchRow(
            kit,
            Toggle(
                R.string.app_voice_beat,
                R.string.app_voice_beat_on,
                R.string.app_voice_beat_off,
                SettingKeys.LINK_NATIVE_AI_PAGE_BEAT,
            ),
        )
}
