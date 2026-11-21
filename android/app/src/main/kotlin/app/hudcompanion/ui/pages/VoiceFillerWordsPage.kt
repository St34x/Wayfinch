// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.KitSwitch
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.ui.PageId
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

/**
 * Voice > Filler words (I-15b v4, operator 2026-11-20 ~11:00; design `voice-filler-words.md` frames 2, 3, 11), a
 * sub-page (back button, no bottom bar): card 1 the master switch `Remove filler words` (`voice.filter_fillers`); under
 * the header `Languages` ONE card with one row per language of the roster, in roster order (title = its own name,
 * summary = the size of its list, switched off `Off · 9 words`; trailing = a switch THEN a chevron: a tap on the row
 * opens the language's page, the switch toggles `voice.filler_languages` and never opens), last the row `Add
 * language` (opens [AddLanguageSheet]); then the footer. An empty roster shows `No languages yet` and `Add language`,
 * the master summary `Nothing is taken out until you add a language` and no footer. Master off: the rows, their
 * switches and `Add language` are dimmed (the kit's 38 %) and dead. Read again whenever the page comes back in front.
 */
internal object VoiceFillerWordsPage {
    fun build(
        context: Context,
        style: KitStyle,
        go: (PageId, String?) -> Unit,
        back: () -> Unit,
    ): PageFrame {
        val store = SettingsStore(PrefsSettingsStorage(context), SettingsLog {})
        FillerRoster.migrate(store)
        val frame = PageFrame(context, style, context.getString(R.string.app_voice_filler_row), back)
        val page = RosterPage(context, style, store, go)
        page.build(frame)
        frame.doOnDetach { page.close() } // a sheet never outlives its page
        return frame
    }

    /** The master card, the roster card and its footer, drawn again when what they show changed. */
    private class RosterPage(
        private val context: Context,
        private val style: KitStyle,
        private val store: SettingsStore,
        private val go: (PageId, String?) -> Unit,
    ) {
        private val card = Card(context, style)
        private val footer = FillerWordsPage.footer(style, context.getString(R.string.app_voice_languages_note))
        private var master: ListRow? = null
        private var shown: List<Any>? = null
        private var sheet: AddLanguageSheet? = null

        fun build(frame: PageFrame) {
            val row = masterRow()
            master = row
            frame.addBlock(Card(context, style).also { it.addRow(row) })
            frame.addSection(context.getString(R.string.app_voice_languages_header))
            frame.addBlock(card)
            frame.addBlock(footer)
            redraw()
            // the page is kept while a language page is in front: the roster is read again when it is laid out again
            frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> redraw() }
        }

        fun close() {
            sheet?.dismiss()
            sheet = null
        }

        private fun masterRow(): ListRow {
            val summary = { on: Boolean ->
                val empty = FillerRoster.roster(store).isEmpty()
                val id =
                    when {
                        empty -> R.string.app_voice_empty_master_sum
                        on -> R.string.app_voice_filter_on
                        else -> R.string.app_voice_filter_off
                    }
                context.getString(id)
            }
            val write = { on: Boolean ->
                store.set(SettingKeys.VOICE_FILTER_FILLERS, on)
                redraw()
            }
            val title = context.getString(R.string.app_voice_filter)
            val on = store.get(SettingKeys.VOICE_FILTER_FILLERS)
            return ListRow(context, style, RowContent(title, trailing = RowSwitch(on, write, summary)))
        }

        /** Rebuilds the roster card when the roster, the switched-on list, a list size or the master changed. */
        private fun redraw() {
            val roster = FillerRoster.roster(store)
            val listed = store.get(SettingKeys.VOICE_FILLER_LANGUAGES)
            val filter = store.get(SettingKeys.VOICE_FILTER_FILLERS)
            val now = listOf(roster, listed, filter, roster.map { FillerRoster.words(store, it).size })
            if (now == shown) return
            shown = now
            master?.let { it.checked = filter } // rewrites its summary (the empty roster has its own line)
            card.removeAllViews()
            if (roster.isEmpty()) card.addRow(emptyRow())
            for (code in roster) card.addRow(languageRow(code, code in listed, filter))
            card.addRow(addRow(filter))
            footer.visibility = if (roster.isEmpty()) View.GONE else View.VISIBLE
        }

        private fun emptyRow(): ListRow {
            val title = context.getString(R.string.app_voice_empty_row)
            val sum = context.getString(R.string.app_voice_empty_row_sum)
            return ListRow(context, style, RowContent(title, sum))
        }

        private fun languageRow(
            code: String,
            on: Boolean,
            live: Boolean,
        ): ListRow {
            val name = LanguageNames.entryOf(code, FillerWordsPage.uiLocale(context))?.native ?: code
            val row = ListRow(context, style, RowContent(name, wordsSummary(code, on), trailing = RowTrailing.Chevron))
            row.setOnClickListener { go(PageId.FILLER_LANGUAGE, code) }
            val switch = KitSwitch(context, style).also { it.on = on }
            val host = FrameLayout(context) // the switch's own target: the kit's 48 dp touch floor
            host.minimumWidth = style.px(Size.TOUCH_MIN_DP)
            host.minimumHeight = style.px(Size.TOUCH_MIN_DP)
            host.addView(switch, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            host.contentDescription = name
            host.setOnClickListener {
                FillerLanguagesModel.set(store, code, !switch.on)
                redraw()
            }
            row.addView(host, row.indexOfChild(row.chevronView), LinearLayout.LayoutParams(WRAP, WRAP))
            VoiceValueRows.dim(row, live, live)
            host.isEnabled = live
            return row
        }

        /** `9 words`, `1 word`, `No words yet`; switched off `Off · 9 words`. */
        private fun wordsSummary(
            code: String,
            on: Boolean,
        ): String {
            val count = FillerRoster.words(store, code).size
            val size =
                if (count == 0) {
                    context.getString(R.string.app_voice_lang_words_none)
                } else {
                    context.resources.getQuantityString(R.plurals.app_voice_lang_words, count, count)
                }
            return if (on) size else context.getString(R.string.app_voice_lang_words_off, size)
        }

        private fun addRow(live: Boolean): ListRow {
            val title = context.getString(R.string.app_voice_add_title)
            val row = ListRow(context, style, RowContent(title, trailing = RowTrailing.Chevron))
            row.setOnClickListener { openSheet() }
            VoiceValueRows.dim(row, live, live)
            return row
        }

        private fun openSheet() {
            close()
            val roster = FillerRoster.roster(store)
            sheet =
                AddLanguageSheet(context, style, roster) { code ->
                    close()
                    if (code == null) {
                        go(PageId.OTHER_LANGUAGE, null)
                    } else if (FillerRoster.addLanguage(store, code)) {
                        go(PageId.FILLER_LANGUAGE, code)
                    }
                }.also { it.show() }
        }
    }

    private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
}
