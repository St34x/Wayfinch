// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.audio.stt.FillerTables
import app.hudcompanion.conversation.FillerRoster
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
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
import app.hudcompanion.ui.PageId
import app.hudcompanion.uitokens.generated.Shape
import app.hudcompanion.uitokens.generated.Space
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The sheet `Add language` of the sub-page Filler words (I-15b v4, design `voice-filler-words.md` section 2, frames 7,
 * 8): the title with the text button `Close` at its right (the scrim, a swipe and Back also close it, nothing changes),
 * the field `Search languages`, then one row per language the platform knows (`Italian (Italiano)`, A-Z by the UI
 * name, [LanguageNames.all]); a search keeps the rows whose code or names contain the text ([LanguageNames.matches])
 * and marks in each row that can be picked the letters its title holds, bold on the [MatchChip]
 * ([LanguageNames.marked], frame 7); none left = the line `No language found`; a language of [roster] is a `muted` row
 * with the value `Added` and takes no tap; the last row is always `Other…`. A tap closes the sheet and hands [onPick]
 * the code, or null for `Other…`. The sheet's window resizes above the keyboard (to be proven on a device with the
 * keyboard up).
 */
internal class AddLanguageSheet(
    private val context: Context,
    private val style: KitStyle,
    private val roster: List<String>,
    private val onPick: (String?) -> Unit,
) {
    private val field = KitField(context, style, context.getString(R.string.app_voice_add_search))
    private val none = FillerWordsPage.footer(style, context.getString(R.string.app_voice_add_none))
    private val rows = mutableListOf<Pair<LanguageEntry, ListRow>>()
    private val chip = MatchChip(style)
    private val sheet: KitSheet

    init {
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        field.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.onChange = { filter(it) }
        content.addView(field, LinearLayout.LayoutParams(MATCH, WRAP))
        for (entry in LanguageNames.all(FillerWordsPage.uiLocale(context))) {
            val row = languageRow(entry)
            rows += entry to row
            content.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        none.visibility = View.GONE
        content.addView(none, LinearLayout.LayoutParams(MATCH, WRAP))
        val other = ListRow(context, style, RowContent(context.getString(R.string.app_voice_add_other)))
        other.setOnClickListener { pick(null) }
        content.addView(other, LinearLayout.LayoutParams(MATCH, WRAP))
        val title = context.getString(R.string.app_voice_add_title)
        sheet = KitSheet(context, style, KitSheetSpec(title, content = content))
        closeBesideTitle()
        sheet.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    fun show() = sheet.show()

    fun dismiss() = sheet.dismiss()

    private fun languageRow(entry: LanguageEntry): ListRow {
        val added = entry.code in roster
        val word = context.getString(R.string.app_voice_add_added)
        val trailing = if (added) RowTrailing.Value(word) else RowTrailing.None
        val row = ListRow(context, style, RowContent(entry.label, trailing = trailing))
        if (added) {
            row.titleView.setTextColor(style.muted) // muted and dead, still readable (no 38 % mix)
        } else {
            row.setOnClickListener { pick(entry.code) }
        }
        return row
    }

    private fun pick(code: String?) {
        sheet.dismiss()
        onPick(code)
    }

    private fun filter(query: String) {
        var shown = 0
        for ((entry, row) in rows) {
            val keep = LanguageNames.matches(entry, query)
            row.visibility = if (keep) View.VISIBLE else View.GONE
            if (keep && entry.code !in roster) row.titleView.text = title(entry.label, query)
            if (keep) shown++
        }
        none.visibility = if (shown == 0) View.VISIBLE else View.GONE
    }

    /** [label] with the letters the search marks ([LanguageNames.marked]) bold on the [chip]; plain without a mark. */
    private fun title(
        label: String,
        query: String,
    ): CharSequence {
        val letters = LanguageNames.marked(label, query) ?: return label
        val end = letters.last + 1
        return SpannableString(label).apply {
            setSpan(StyleSpan(Typeface.BOLD), letters.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(chip, letters.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** The kit sheet puts its title alone on a line: here the title shares it with the text button `Close`. */
    private fun closeBesideTitle() {
        val title = sheet.titleView
        val block = title.parent as LinearLayout
        val at = block.indexOfChild(title)
        block.removeView(title)
        val label = context.getString(R.string.app_voice_add_close)
        val close = KitAction(KitButtonSpec(label, KitButtonStyle.TEXT)) { sheet.cancel() }
        val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        line.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        line.addView(KitButton(context, style, close), LinearLayout.LayoutParams(WRAP, WRAP))
        block.addView(line, at, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}

/**
 * The chip under the letters a search marks in an Add language row (design `voice-filler-words.md` section 2.2,
 * sheet `voice-filler-words-v4.jpg` frame 7, drawn by its renderer `title_hl`): an `outline_variant` box with the
 * 4 dp corner, 4 dp in from the top and the bottom of the line, [PAD_DP] wider than the letters on each side, and the
 * letters in `on_surface` (bold from the bold span over the same letters). A text span, no new kit part.
 */
private class MatchChip(
    private val style: KitStyle,
) : ReplacementSpan() {
    private val pad = style.px(PAD_DP).toFloat()
    private val inset = style.px(Space.Phone.XS_DP) // ui-literal-ok: the renderer's 4 dp line inset, no text chip
    private val corner = style.px(Shape.Phone.XS_DP).toFloat() // ui-literal-ok: the renderer's 4 dp chip corner

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int {
        fm?.let { paint.getFontMetricsInt(it) }
        return (paint.measureText(text, start, end) + 2 * pad).roundToInt()
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val width = paint.measureText(text, start, end)
        val ink = paint.color
        val right = x + width + 2 * pad
        paint.color = style.outlineVariant
        canvas.drawRoundRect(x, (top + inset).toFloat(), right, (bottom - inset).toFloat(), corner, corner, paint)
        paint.color = style.onSurface
        canvas.drawText(text, start, end, x + pad, y.toFloat(), paint)
        paint.color = ink
    }

    private companion object {
        const val PAD_DP = 3 // ui-literal-ok: the renderer's 3 dp chip side padding (title_hl), no 3 dp token
    }
}

/**
 * The page `Other language` (I-15b v4, design section 2.6, frame 12), opened by `Other…` of the Add language sheet:
 * the field `Language code` with `Add` ([FillerWordsPage.adder]), under it a live line with the platform's names of the
 * typed code (`Swedish · svenska`) and the footer. `Add` takes 2-3 letters before any `-` or `_` that the platform
 * names ([LanguageNames.codeOf]), else `Not a language code`; a language of the roster: `Already in the list`. A taken
 * code joins the roster switched on with its shipped list or none, and its page replaces this one.
 */
internal object OtherLanguagePage {
    fun build(
        context: Context,
        style: KitStyle,
        go: (PageId, String?) -> Unit,
        back: () -> Unit,
    ): PageFrame {
        val store = SettingsStore(PrefsSettingsStorage(context), SettingsLog {})
        val frame = PageFrame(context, style, context.getString(R.string.app_voice_other_title), back)
        val field = KitField(context, style, context.getString(R.string.app_voice_other_field))
        field.input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val live = FillerWordsPage.footer(style, "")
        val ui = FillerWordsPage.uiLocale(context)
        field.onChange = { text ->
            field.error = null
            live.text = liveName(context, text, ui)
        }
        val add: () -> Unit = {
            val (code, problem) = LanguageNames.codeOf(field.value, FillerRoster.roster(store), ui)
            when {
                problem == CodeProblem.ALREADY -> {
                    field.error = context.getString(R.string.app_voice_words_err_known)
                }

                code == null -> {
                    field.error = context.getString(R.string.app_voice_other_err_code)
                }

                FillerRoster.addLanguage(store, code) -> {
                    back()
                    go(PageId.FILLER_LANGUAGE, code)
                }
            }
        }
        frame.addBlock(FillerWordsPage.adder(style, field, context.getString(R.string.app_voice_words_add), add))
        frame.addBlock(live)
        frame.addBlock(FillerWordsPage.footer(style, context.getString(R.string.app_voice_other_note)))
        return frame
    }

    /** `Swedish · svenska`: the typed code's name in the UI language and in itself (the platform's), or nothing. */
    private fun liveName(
        context: Context,
        text: String,
        ui: Locale,
    ): String {
        val code = FillerTables.languageOf(text.trim())
        val entry = code?.let { LanguageNames.entryOf(it, ui) } ?: return ""
        val locale = Locale.forLanguageTag(entry.code)
        return context.getString(R.string.app_voice_other_name, entry.name, locale.getDisplayLanguage(locale))
    }
}
