// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import app.hudcompanion.shell.R
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.uitokens.generated.Type

/**
 * A list of choices inside a sheet: one row per entry of [labels], the entry [selected] (its index, or null when none
 * is chosen yet) marked. A tap on a row closes the sheet and calls [onPick] with the row's index.
 */
public data class KitSheetChoices(
    val labels: List<CharSequence>,
    val selected: Int?,
    val onPick: (Int) -> Unit,
) {
    init {
        require(labels.isNotEmpty()) { "a choice list needs at least one choice" }
        require(selected == null || selected in labels.indices) { "selected $selected is not a row" }
    }
}

/**
 * What a bottom sheet shows (R26): a [title], an optional [body], an optional [content] view and an optional list of
 * [choices], then the actions: a [confirm] (one full-width button) or, with a [dismiss] beside it, a button pair. A
 * sheet needs a confirm, choices or content, and a [dismiss] only beside a [confirm]. A [confirm] with
 * [KitButtonSpec.onSafeSurface] makes the whole sheet a safe surface.
 */
public data class KitSheetSpec(
    val title: CharSequence,
    val body: CharSequence? = null,
    val confirm: KitAction? = null,
    val dismiss: KitAction? = null,
    val choices: KitSheetChoices? = null,
    val content: View? = null,
) {
    init {
        require(confirm != null || choices != null || content != null) { "a sheet needs a confirm, choices or content" }
        require(dismiss == null || confirm != null) { "a dismiss action needs a confirm beside it" }
    }
}

/**
 * An action of a sheet is a nested button: the [confirm] one is the filled full-width button of the reference (a
 * destructive one keeps its style and its word), the other an outlined button; [safe] puts both on the safe palette.
 */
internal fun sheetAction(
    action: KitAction,
    confirm: Boolean,
    safe: Boolean,
): KitAction {
    val destructive = action.spec.style == KitButtonStyle.DESTRUCTIVE
    val style =
        when {
            confirm && destructive -> KitButtonStyle.DESTRUCTIVE
            confirm -> KitButtonStyle.FILLED
            else -> KitButtonStyle.OUTLINED
        }
    return KitAction(action.spec.copy(style = style, inContainer = true, onSafeSurface = safe), action.onClick)
}

/**
 * The sheet's bottom padding: the content padding when buttons end the sheet (rows end it without), plus the height of
 * the navigation bar.
 */
internal fun sheetBottomPaddingPx(
    paddingPx: Int,
    hasActions: Boolean,
    navigationBarPx: Int,
): Int = (if (hasActions) paddingPx else 0) + navigationBarPx

private class SheetActions(
    val view: View?,
    val confirm: KitButton?,
    val dismiss: KitButton?,
)

private fun sheetActions(
    context: Context,
    style: KitStyle,
    spec: KitSheetSpec,
    safe: Boolean,
): SheetActions {
    val confirm = spec.confirm?.let { sheetAction(it, confirm = true, safe = safe) }
    val dismiss = spec.dismiss?.let { sheetAction(it, confirm = false, safe = safe) }
    return when {
        confirm == null -> {
            SheetActions(null, null, null)
        }

        dismiss == null -> {
            KitButton(context, style, confirm).let { SheetActions(it, it, null) }
        }

        else -> {
            val pair = KitButtonPair(context, style, dismiss, confirm)
            SheetActions(pair, pair.primaryButton, pair.secondaryButton)
        }
    }
}

/**
 * The one bottom sheet of the kit (operator decision NR-4 B: every confirm and every choice is a bottom sheet;
 * reference R26): a platform dialog window over the dimmed page, gravity bottom, edge to edge, holding a frame in the
 * sheet's surface with the dialog padding, the top corners rounded and the bottom square, then the title (22/28), the
 * text (16/24), both centred when the sheet has a confirm (R26) and at the start when it only lists choices, the
 * [KitSheetSpec.content] and the choice rows, and below them the actions, 24 dp apart. The title,
 * the text, the content and the rows scroll in the room the window leaves, so the actions are always reachable (a
 * long text at 360 x 640 and font 200 %). Back and a tap on the dimmed page close the sheet and act as the
 * [KitSheetSpec.dismiss] action (a sheet without one just closes); the actions of a confirm close nothing by
 * themselves, the caller does, and a tap on a choice row closes the sheet and then calls [KitSheetChoices.onPick].
 * The window is `FLAG_SECURE` like the screens (unless the Allow screenshots setting is on), rejects touches while
 * another window covers it, keeps the navigation bar's inset below the last view, and nothing is focused when it
 * opens, so the destructive action is never preselected. TalkBack reads the title, the text and the buttons in that
 * order.
 */
public class KitSheet(
    context: Context,
    private val style: KitStyle,
    private val spec: KitSheetSpec,
) : Dialog(context) {
    private val safe = spec.confirm?.spec?.onSafeSurface == true
    private val look = sheetLook(safe, style.night, style.surface, style.onSurface)

    /** The sheet itself: the frame that holds the scrolling text and the actions. */
    public val frame: LinearLayout = LinearLayout(context)
    public val titleView: TextView = style.text(Type.Phone.TITLE_SP, Type.Phone.TITLE_LINE_SP, look.text)

    /** The title, the text, the content and the rows; it scrolls when they are taller than the window leaves. */
    public val scroll: ScrollView = ScrollView(context)
    private val actions = sheetActions(context, style, spec, safe)
    public val confirmButton: KitButton? = actions.confirm
    public val dismissButton: KitButton? = actions.dismiss

    /** The choice rows, in the order of [KitSheetChoices.labels]. */
    public val rows: List<ListRow> = spec.choices?.let { choiceRows(it) }.orEmpty()

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val pad = style.px(KitGeometry.SHEET_PADDING_DP)
        val hasActions = actions.view != null
        frame.orientation = LinearLayout.VERTICAL
        frame.filterTouchesWhenObscured = true
        frame.accessibilityPaneTitle = spec.title
        frame.background = surface()
        frame.elevation = style.px(KitGeometry.SHEET_ELEVATION_DP).toFloat()
        frame.setPadding(pad, pad, pad, sheetBottomPaddingPx(pad, hasActions, 0))
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.navigationBars())
            view.setPadding(pad, pad, pad, sheetBottomPaddingPx(pad, hasActions, bars.bottom))
            insets
        }
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.addView(textBlock(), FrameLayout.LayoutParams(MATCH, WRAP))
        frame.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        actions.view?.let {
            val toActions = style.px(KitGeometry.SHEET_TO_ACTIONS_DP)
            frame.addView(it, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = toActions })
        }
        setContentView(frame, ViewGroup.LayoutParams(MATCH, WRAP))
        showAtTheBottom()
        setCanceledOnTouchOutside(true)
        setOnCancelListener { spec.dismiss?.onClick?.invoke() }
    }

    private fun surface(): GradientDrawable {
        val radius = style.px(KitGeometry.SHEET_RADIUS_DP).toFloat()
        return GradientDrawable().apply {
            setColor(look.surface)
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
    }

    private fun showAtTheBottom() {
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(MATCH, WRAP)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(android.R.style.Animation_InputMethod)
            decorView.filterTouchesWhenObscured = true
        }
        if (!ScreenCapture.allowed(context)) ScreenCapture.secure(this)
    }

    private fun textBlock(): LinearLayout {
        val gap = style.px(KitGeometry.BUTTON_GAP_DP)
        val block = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val across = if (spec.confirm != null) Gravity.CENTER_HORIZONTAL else Gravity.START // R26: a confirm is centred
        titleView.text = spec.title
        titleView.gravity = across
        titleView.isAccessibilityHeading = true
        block.addView(titleView, LinearLayout.LayoutParams(MATCH, WRAP))
        spec.body?.let { body ->
            val view = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, look.text)
            view.text = body
            view.gravity = across
            block.addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = gap })
        }
        spec.content?.let { block.addView(it, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = gap }) }
        rows.forEach { block.addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
        return block
    }

    /**
     * One row per choice; the chosen one has the Check at its end (design settings-subpages 3.1, T4) and, for TalkBack,
     * the state `Selected`; the others have the place empty. The row is announced as a checkable choice.
     */
    private fun choiceRows(choices: KitSheetChoices): List<ListRow> =
        choices.labels.mapIndexed { index, label ->
            val chosen = index == choices.selected
            val word = context.getString(R.string.kit_choice_selected)
            ListRow(context, style, RowContent(label, trailing = RowTrailing.Check(chosen))).also { row ->
                row.isSelected = chosen
                ViewCompat.setStateDescription(row, if (chosen) word else null)
                row.setOnClickListener {
                    dismiss()
                    choices.onPick(index)
                }
            }
        }
}
