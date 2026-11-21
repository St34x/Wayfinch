// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnDetach
import app.hudcompanion.R
import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingKey
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import app.hudcompanion.uitokens.generated.Type
import java.util.Locale
import app.hudcompanion.shell.kit.RowTrailing.Switch as RowSwitch

/**
 * The page of ONE filler language (I-15; v4 of I-15b, operator 2026-11-20 ~11:00, design `voice-filler-words.md`
 * frames 4-6, 9, 10), a sub-page (back button, no bottom bar), top to bottom: the card `Use this language` (its switch
 * edits `voice.filler_languages`) with its footer; under the header `Words` ONE card, one row per word of the stored
 * list `voice.filler_words.<language>` (a ` @unit` mark not shown) whose tap deletes it at once, or `No words added
 * yet`; directly under it the field `New word` and `Add` ([WordsCard]); then, only with a shipped table, `Restore
 * default words` (disabled while the list is the shipped one) and, for every language, the red `Remove language`;
 * each opens a confirm sheet. Everything stays on the phone.
 */
internal object FillerWordsPage {
    fun build(
        context: Context,
        style: KitStyle,
        language: String,
        back: () -> Unit,
    ): PageFrame {
        val store = SettingsStore(PrefsSettingsStorage(context), SettingsLog {})
        FillerRoster.migrate(store)
        val page = LanguagePage(context, style, store, language)
        val frame = PageFrame(context, style, context.getString(R.string.app_voice_words_title, page.name), back)
        page.build(frame, back)
        frame.doOnDetach { page.close() } // a sheet never outlives its page
        return frame
    }

    /** The language's name in the UI language, from the platform (`Russian`); the code when it has none. */
    fun nameOf(
        context: Context,
        code: String,
    ): String = LanguageNames.entryOf(code, uiLocale(context))?.name ?: code

    /** The UI language of [context]: the locale the language names are written in. */
    fun uiLocale(context: Context): Locale = context.resources.configuration.locales[0]

    /** A footer under a card of the filler pages: [text] as a `muted` caption that wraps over every line it needs. */
    fun footer(
        style: KitStyle,
        text: String,
    ): TextView {
        val sp = Type.Phone.CAPTION_SP // ui-literal-ok: the kit has no footer element, a caption as AssistantViews
        val line = Type.Phone.CAPTION_LINE_SP // ui-literal-ok: the same caption line height
        return style.text(sp, line, style.muted).also { it.text = text }
    }

    /**
     * The kit field [field] with the text button [label] at its end, the button calling [onAdd]: the add row of the
     * language page (`New word`) and of the `Other language` page (`Language code`).
     */
    fun adder(
        style: KitStyle,
        field: KitField,
        label: String,
        onAdd: () -> Unit,
    ): LinearLayout {
        val context = field.context
        field.input.imeOptions = EditorInfo.IME_ACTION_DONE
        field.input.setOnEditorActionListener { _, _, _ -> true.also { onAdd() } }
        val button = KitButton(context, style, KitAction(KitButtonSpec(label, KitButtonStyle.TEXT)) { onAdd() })
        val row = LinearLayout(context).apply { gravity = Gravity.TOP }
        row.addView(field, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(button, LinearLayout.LayoutParams(WRAP, WRAP))
        return row
    }

    /** The switch, the footer, the two action rows of one language page and their confirm sheets. */
    private class LanguagePage(
        private val context: Context,
        private val style: KitStyle,
        private val store: SettingsStore,
        private val language: String,
    ) {
        val name: String = nameOf(context, language)
        private val words = WordsCard(context, style, store, requireNotNull(SettingKeys.fillerWords(language)))
        private var restore: ListRow? = null
        private var sheet: KitSheet? = null

        fun build(
            frame: PageFrame,
            back: () -> Unit,
        ) {
            frame.addBlock(Card(context, style).also { it.addRow(useRow()) })
            frame.addBlock(footer(style, context.getString(R.string.app_voice_words_note)))
            frame.addSection(context.getString(R.string.app_voice_words_header))
            words.onEdit = { settle() }
            words.build(frame)
            if (FillerTables.hasShipped(language)) {
                val row = restoreRow()
                restore = row
                frame.addBlock(Card(context, style).also { it.addRow(row) })
            }
            frame.addBlock(Card(context, style).also { it.addRow(removeRow(back)) })
            settle()
        }

        fun close() {
            sheet?.dismiss()
            sheet = null
        }

        private fun useRow(): ListRow {
            val on = FillerLanguagesModel.isOn(store.get(SettingKeys.VOICE_FILLER_LANGUAGES), language)
            val summary = { now: Boolean ->
                context.getString(if (now) R.string.app_voice_lang_use_on else R.string.app_voice_lang_use_off)
            }
            val write = { now: Boolean -> FillerLanguagesModel.set(store, language, now).let {} }
            val title = context.getString(R.string.app_voice_lang_use)
            return ListRow(context, style, RowContent(title, trailing = RowSwitch(on, write, summary)))
        }

        private fun restoreRow(): ListRow {
            val count = FillerTables.shipped(language).size
            val sum = context.resources.getQuantityString(R.plurals.app_voice_restore_sum, count, count)
            val row = ListRow(context, style, RowContent(context.getString(R.string.app_voice_restore_row), sum))
            row.setOnClickListener { askRestore(count) }
            return row
        }

        private fun removeRow(back: () -> Unit): ListRow {
            val row = ListRow(context, style, RowContent(context.getString(R.string.app_voice_lang_remove_row)))
            row.titleView.setTextColor(style.critical)
            row.setOnClickListener { askRemove(back) }
            return row
        }

        private fun askRestore(count: Int) {
            val body = context.resources.getQuantityString(R.plurals.app_voice_restore_body, count, count)
            ask(context.getString(R.string.app_voice_restore_title, name), body, R.string.app_voice_restore_confirm) {
                FillerRoster.restoreDefault(store, language)
                words.fill()
                settle()
            }
        }

        private fun askRemove(back: () -> Unit) {
            val count = FillerRoster.words(store, language).size
            val plural =
                if (FillerTables.hasShipped(language)) {
                    R.plurals.app_voice_lang_remove_body
                } else {
                    R.plurals.app_voice_lang_remove_body_none
                }
            val body =
                if (count == 0) {
                    context.getString(R.string.app_voice_lang_remove_body_empty, name)
                } else {
                    context.resources.getQuantityString(plural, count, count, name)
                }
            ask(context.getString(R.string.app_voice_lang_remove_title, name), body, R.string.app_voice_words_remove) {
                FillerRoster.removeLanguage(store, language)
                back()
            }
        }

        /** The destructive confirm sheet of `GlassesPage` (PS-51): Cancel, Back and a tap outside change nothing. */
        private fun ask(
            title: String,
            body: String,
            confirm: Int,
            then: () -> Unit,
        ) {
            close()
            val yes = KitButtonSpec(context.getString(confirm), KitButtonStyle.DESTRUCTIVE)
            val no = KitButtonSpec(context.getString(R.string.app_dialog_cancel))
            val go = {
                close()
                then()
            }
            val spec = KitSheetSpec(title, body, confirm = KitAction(yes, go), dismiss = KitAction(no) { close() })
            sheet = KitSheet(context, style, spec).also { it.show() }
        }

        /** `Restore default words` is disabled (the kit's 38 %) while the list is the shipped one. */
        private fun settle() {
            val row = restore ?: return
            val live = !FillerRoster.isDefault(store, language)
            VoiceValueRows.dim(row, live, live)
        }
    }

    /**
     * The `Words` card of a language page and, directly under it, the field `New word` with `Add`: one row per stored
     * word (shown without a ` @unit` mark), a tap deletes it at once with no confirm; an error shows under the field.
     */
    private class WordsCard(
        private val context: Context,
        private val style: KitStyle,
        private val store: SettingsStore,
        private val key: SettingKey<List<String>>,
    ) {
        private val card = Card(context, style)
        private val field = KitField(context, style, context.getString(R.string.app_voice_words_field))

        /** Called after every change of the list. */
        var onEdit: () -> Unit = {}

        /** Puts the list card and, under it, the field with its button on [frame]. */
        fun build(frame: PageFrame) {
            field.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            field.onChange = { field.error = null }
            val adderRow = adder(style, field, context.getString(R.string.app_voice_words_add)) { add() }
            fill()
            frame.addBlock(card)
            frame.addBlock(adderRow)
        }

        /** Draws the words again: one row each, a tap deletes it; one row that says so when there is none. */
        fun fill() {
            card.removeAllViews()
            val words = store.get(key)
            if (words.isEmpty()) {
                card.addRow(ListRow(context, style, RowContent(context.getString(R.string.app_voice_words_none))))
            }
            val removeWord = context.getString(R.string.app_voice_words_remove)
            for (word in words.map { it.removeSuffix(UNIT).trimEnd() }) {
                val row = ListRow(context, style, RowContent(word, trailing = RowTrailing.Value(removeWord)))
                row.setOnClickListener { change(FillerWordsModel.remove(store.get(key), word)) }
                card.addRow(row)
            }
        }

        private fun add() {
            val result = FillerWordsModel.add(store.get(key), field.value)
            when (result.problem) {
                null -> {
                    field.value = ""
                    change(result.words)
                }

                WordProblem.EMPTY -> {
                    field.error = context.getString(R.string.app_voice_words_err_empty)
                }

                WordProblem.INVALID -> {
                    field.error = context.getString(R.string.app_voice_words_err_invalid)
                }

                WordProblem.KNOWN -> {
                    field.error = context.getString(R.string.app_voice_words_err_known)
                }
            }
        }

        private fun change(words: List<String>) {
            store.set(key, words)
            fill()
            onEdit()
        }
    }

    private const val UNIT = " @unit"
    private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
}
