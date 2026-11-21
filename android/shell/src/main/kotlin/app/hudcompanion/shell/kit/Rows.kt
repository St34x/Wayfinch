// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.hudcompanion.shell.R
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/** What stands at the end of a [ListRow]: nothing, a chevron, a value, a switch, a button or a check (one of six). */
public sealed interface RowTrailing {
    /** Nothing at the row's end. */
    public data object None : RowTrailing

    /** A 24 dp chevron: the row opens something. */
    public data object Chevron : RowTrailing

    /** A right-aligned [text], with a [chevron] after it when the row opens something too. */
    public data class Value(
        val text: CharSequence,
        val chevron: Boolean = false,
    ) : RowTrailing

    /**
     * The 52 x 32 [KitSwitch], the whole row toggling it. The state is also written in the summary line
     * ([summaryFor]: by default the words On and Off; [stateWords] false leaves a row that has no summary of its own
     * without that line, a 56 dp row). A [locked] switch keeps its state: only the switch is drawn at 38 % and the row
     * is no target, its text stays in full colour. [onChange] gets the new state after a tap, not after
     * [ListRow.checked] is set.
     */
    public data class Switch(
        val checked: Boolean = false,
        val onChange: ((Boolean) -> Unit)? = null,
        val summaryFor: ((Boolean) -> CharSequence)? = null,
        val locked: Boolean = false,
        val stateWords: Boolean = true,
    ) : RowTrailing

    /** A button of the row: the row builds the [KitButton] of [action]. */
    public class Action(
        public val action: KitAction,
    ) : RowTrailing

    /**
     * One choice of a single-choice card: the 24 dp `check` glyph in `on_surface` at the chevron's place while
     * [checked], nothing (the place stays empty) on the others. The row is announced as a selected or unselected
     * choice; setting [ListRow.checked] moves the check. The row's own click listener picks the choice.
     */
    public data class Check(
        val checked: Boolean = false,
    ) : RowTrailing
}

/** What a list row shows: [title]; a [summary] line (makes it a two-line, 72 dp row); the [trailing] at its end. */
public data class RowContent(
    val title: CharSequence,
    val summary: CharSequence? = null,
    val icon: Drawable? = null,
    val trailing: RowTrailing = RowTrailing.None,
)

/** Whether this row trailing draws a chevron: the chevron itself or a value that opens something. */
internal fun RowTrailing.showsChevron(): Boolean = this is RowTrailing.Chevron || (this is RowTrailing.Value && chevron)

/** The summary line a row shows: its own, else the state words of a switch trailing, else none. */
internal fun RowContent.shownSummary(
    on: Boolean,
    words: (Boolean) -> CharSequence,
): CharSequence? =
    summary ?: (trailing as? RowTrailing.Switch)?.takeIf { it.stateWords }?.let { (it.summaryFor ?: words)(on) }

/**
 * A list row inside a [Card] (PS §2): at least 56 dp high, 72 dp with a summary line; optional 24 dp leading icon and
 * one [RowTrailing] (chevron, value `label` `muted` with end ellipsis, the 52 x 32 [KitSwitch] or a button); the whole
 * row is the target with a ripple on press (set a click listener on the row; a facts row without one is not a target;
 * a switch row toggles on a tap and TalkBack announces a switch that is checked or not).
 */
public open class ListRow(
    context: Context,
    private val style: KitStyle,
    content: RowContent,
) : LinearLayout(context) {
    private val trailing = content.trailing
    private val ownSummary = content.summary
    private val switchSpec = trailing as? RowTrailing.Switch
    private val checkSpec = trailing as? RowTrailing.Check
    private val words = { on: Boolean -> context.getString(stateWord(on)) }
    private val icon = content.icon?.let { ImageView(context).apply { setImageDrawable(it) } }
    private val track: KitSwitch? = switchSpec?.let { KitSwitch(context, style) }
    public val titleView: TextView = style.text(Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface)
    public val summaryView: TextView? =
        content
            .shownSummary(switchSpec?.checked == true, words)
            ?.let { style.text(Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, style.muted) }
    public val chevronView: View? =
        if (trailing.showsChevron()) GlyphView(context, style, KitGlyph.CHEVRON) else null
    private val valueView: TextView? = (trailing as? RowTrailing.Value)?.let { valueText(it.text) }

    /** The 24 dp check of a choice row (drawn or hidden, its place stays); null on any other row. */
    public val checkView: View? =
        checkSpec?.let { GlyphView(context, style, KitGlyph.CHECK, style.onSurface) }

    /** True for a row that is one choice of a single-choice card (a [RowTrailing.Check] row). */
    public val isChoice: Boolean = checkSpec != null

    /** Called with the new state after a tap on a switch row. */
    public var onChange: ((Boolean) -> Unit)? = switchSpec?.onChange

    /**
     * Whether the switch of a switch row is on (redraws the track and rewrites the summary line) or the choice of a
     * choice row is the chosen one (shows or hides the check).
     */
    public var checked: Boolean = (switchSpec?.checked ?: checkSpec?.checked) == true
        set(value) {
            field = value
            track?.on = value
            checkView?.visibility = if (value) View.VISIBLE else View.INVISIBLE
            if (switchSpec != null && ownSummary == null) summaryView?.text = (switchSpec.summaryFor ?: words)(value)
        }

    /** The text of a [RowTrailing.Value] row (empty on any other row); a new text shows at once. */
    public var value: CharSequence
        get() = valueView?.text?.toString().orEmpty()
        set(text) {
            valueView?.text = text
        }

    /** The drawn switch of a switch row (not a target of its own, the row is); null on any other row. */
    public val switchView: View? get() = track

    /**
     * Whether the switch of a switch row is locked (the last switch on, the home agent): the switch is drawn at 38 %
     * and announced as disabled, a tap does nothing and the row has no press ripple; the title and the summary keep
     * their full colour. TalkBack still reads the row as one stop.
     */
    public var locked: Boolean = switchSpec?.locked == true
        set(value) {
            field = value
            applyLock()
        }

    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = style.px(KitGeometry.rowMinHeightDp(summaryView != null))
        background = style.ripple()
        foreground = style.focusRing(0f) // the card clips the ring to its rounded corners
        val side = style.px(Space.Phone.S_DP)
        setPadding(0, side, 0, side)
        icon?.let {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            val size = style.px(KitGeometry.ICON_DP)
            addView(it, LayoutParams(size, size).apply { marginEnd = style.px(KitGeometry.TEXT_START_GAP_DP) })
        }
        val column = LinearLayout(context).apply { orientation = VERTICAL }
        titleView.text = content.title
        titleView.maxLines = KitGeometry.ROW_TITLE_LINES
        titleView.ellipsize = TextUtils.TruncateAt.END
        column.addView(titleView, LayoutParams(MATCH, WRAP))
        summaryView?.let {
            it.text = content.shownSummary(checked, words)
            column.addView(it, LayoutParams(MATCH, WRAP))
        }
        addView(column, LayoutParams(0, WRAP, 1f))
        valueView?.let { addTrailing(it) }
        chevronView?.let { addTrailing(it) }
        (trailing as? RowTrailing.Action)?.let { addTrailing(KitButton(context, style, it.action)) }
        track?.let { becomeSwitchRow(it) }
        checkView?.let { becomeChoiceRow(it) }
    }

    /** A trailing value takes at most [KitGeometry.ROW_VALUE_MAX_SHARE] of the row and is cut, never the title. */
    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val share = (MeasureSpec.getSize(widthMeasureSpec) * KitGeometry.ROW_VALUE_MAX_SHARE).toInt()
        // set only on a change: setMaxWidth asks for a new layout every time
        valueView?.takeIf { share > 0 && it.maxWidth != share }?.maxWidth = share
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** A disabled switch row is drawn at 38 % (design system 2.5), ignores taps and is announced as disabled. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (track != null) alpha = if (enabled) 1f else disabledAlpha()
    }

    /** Where the text starts, from the row's left edge: 40 dp after a leading icon (x 72 of the screen), else 0. */
    public fun textStartPx(): Int =
        if (icon ==
            null
        ) {
            0
        } else {
            style.px(KitGeometry.ICON_DP + KitGeometry.TEXT_START_GAP_DP)
        }

    /** Appends [view] at the row's end, [Space.Phone.S_DP] after the previous trailing element. */
    private fun addTrailing(view: View) {
        addView(view, LayoutParams(WRAP, WRAP).apply { marginStart = style.px(KitGeometry.ICON_GAP_DP) })
    }

    /** The switch trails the row, a tap anywhere toggles it, and TalkBack speaks for it as one checkable switch. */
    private fun becomeSwitchRow(switch: KitSwitch) {
        switch.on = checked
        switch.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the row speaks for it
        addTrailing(switch)
        setOnClickListener {
            if (locked) return@setOnClickListener
            checked = !checked
            onChange?.invoke(checked)
        }
        applyLock()
        ViewCompat.setAccessibilityDelegate(
            this,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.announceAsSwitch(checked, locked)
                }
            },
        )
    }

    /** The check trails the row at the chevron's place; TalkBack reads one checkable, selected or not, choice. */
    private fun becomeChoiceRow(check: View) {
        addTrailing(check)
        check.visibility = if (checked) View.VISIBLE else View.INVISIBLE
        ViewCompat.setAccessibilityDelegate(
            this,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.announceAsChoice(checked)
                }
            },
        )
    }

    /** A locked row is no target (no click, no focus, no ripple) but stays one screen-reader stop. */
    private fun applyLock() {
        track?.locked = locked
        isClickable = !locked
        isFocusable = !locked
        isScreenReaderFocusable = locked
        background = if (locked) null else style.ripple()
    }

    private fun valueText(value: CharSequence): TextView =
        style.text(Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.muted).apply {
            text = value
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private companion object {
        fun stateWord(on: Boolean): Int = if (on) R.string.kit_switch_on else R.string.kit_switch_off
    }
}

/** A section header (PS §2): `label` 14/20 `muted`, one line high at x 32 (card edge plus card padding). */
public open class SectionHeader(
    context: Context,
    style: KitStyle,
    text: CharSequence,
) : TextView(context) {
    init {
        style.format(this, Type.Phone.LABEL_SP, Type.Phone.LABEL_LINE_SP, style.muted)
        this.text = text
        setPaddingRelative(style.px(KitGeometry.CARD_PADDING_DP), 0, 0, 0)
        isAccessibilityHeading = true
    }
}
