// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Parcelable
import android.text.Editable
import android.text.TextWatcher
import android.util.SparseArray
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

/** The outline of a field: its width in dp and its ARGB colour. */
internal data class FieldEdge(
    val widthDp: Int,
    val colour: Int,
)

/**
 * Error beats focus beats rest: 2 dp `critical`, 2 dp `accent`, else 1 dp `outline` (design system 4.8). The chat
 * [composer] (I-118) is calmer: focused is 1 dp `muted`, rest is 1 dp `composer_outline`; its error edge is unchanged.
 */
internal fun fieldEdge(
    focused: Boolean,
    hasError: Boolean,
    night: Boolean,
    composer: Boolean = false,
): FieldEdge {
    val strong = hasError || (focused && !composer)
    val role =
        when {
            hasError -> Role.CRITICAL
            focused -> if (composer) Role.MUTED else Role.ACCENT
            else -> if (composer) Role.COMPOSER_OUTLINE else Role.OUTLINE
        }
    val width = if (strong) Stroke.Phone.MEDIUM_DP else Stroke.Phone.HAIRLINE_DP
    return FieldEdge(width, KitColours.of(role, night))
}

/** The label sits inside the field as body text while the field is empty and unfocused, else floats as a caption. */
internal fun labelFloats(
    focused: Boolean,
    value: CharSequence,
): Boolean = focused || value.isNotEmpty()

/**
 * An outlined text field (PS §2) filled with the `surface` token ("cards, bars, dialogs, fields"; white on the grey
 * page in the light theme): at least 56 dp high, radius 12, 16 dp side padding, the whole box is the target
 * ([input]). The label is inside as body text and floats as a caption once the field is focused or filled. Focused =
 * 2 dp `accent` (not while [editing]); [error] = 2 dp `critical`, a 24 dp warning glyph at the end and the error text
 * (4 dp below, from x 32 of a 16 dp screen margin). TalkBack reads the label as the name of the input (`labelFor`) and
 * the error as its error. [onChange] gets every new text. A [sensitive] field (the enrolment paste field: a token or
 * pairing code) stays out of the saved instance state, which the system holds across process death, and of autofill
 * and content capture; it is off by default.
 */
public class KitField(
    context: Context,
    private val style: KitStyle,
    label: CharSequence,
    private val sensitive: Boolean = false,
) : LinearLayout(context) {
    public val input: EditText = EditText(context)
    public val labelView: TextView = TextView(context)
    private val frame = LinearLayout(context).apply { orientation = VERTICAL }
    private val topSlot = FrameLayout(context)
    private val box = FrameLayout(context)
    private val errorView: TextView = style.text(Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, style.critical)
    private val errorGlyph: View = GlyphView(context, style, KitGlyph.WARNING, style.critical)

    public var onChange: ((String) -> Unit)? = null

    /** The text of the field. */
    public var value: String
        get() = input.text.toString()
        set(text) = input.setText(text)

    /** The error text, or null: with one the field is in the error state. */
    public var error: CharSequence? = null
        set(text) {
            field = text
            refresh()
        }

    /**
     * False: the label is a placeholder only (the chat composer, mockup v2): it stays inside as body text while the
     * field is empty, focused or not, and is gone once there is text; it never floats as a caption.
     */
    public var floatingLabel: Boolean = true
        set(floats) {
            field = floats
            refresh()
        }

    /** How many 48 dp controls [trailing] holds side by side (the chat composer: the mic and Send); set it first. */
    public var trailingSlots: Int = 1

    /** Draws the focused 2 dp `accent` edge while true even without focus (the chat composer while it listens). */
    public var active: Boolean = false
        set(value) {
            field = value
            refresh()
        }

    /**
     * True for the chat composer (I-118): its outline is the calm 1 dp `composer_outline` at rest and 1 dp `muted`
     * while focused (also the editor's hairline while [editing]); [active] and an [error] keep their 2 dp edges. False
     * (every other field): the edges of the design system, 2 dp `accent` focus and 1 dp `outline` rest.
     */
    public var composerLook: Boolean = false
        set(on) {
            field = on
            refresh()
        }

    /**
     * A 48 dp control inside the field's end (the chat composer's Send, mockup v2: no panel behind the input), 4 dp
     * from the edge; the text stops before it. Null: none.
     */
    public var trailing: View? = null
        set(view) {
            field?.let { box.removeView(it) }
            field = view
            val size = style.px(KitGeometry.BACK_BUTTON_DP)
            val end = FrameLayout.LayoutParams(size * trailingSlots, size, Gravity.END or Gravity.CENTER_VERTICAL)
            end.marginEnd = style.px(KitGeometry.BACK_INSET_DP)
            view?.let { box.addView(it, end) }
            refresh()
        }

    /**
     * A 48 dp control inside the field's start (the chat composer's attach glyph, attachments sheet 1 frame 1), 4 dp
     * from the edge as [trailing] is from the end; the text and the hint start after it. Null: none.
     */
    public var leading: View? = null
        set(view) {
            field?.let { box.removeView(it) }
            field = view
            val size = style.px(KitGeometry.BACK_BUTTON_DP)
            val start = FrameLayout.LayoutParams(size, size, Gravity.START or Gravity.CENTER_VERTICAL)
            start.marginStart = style.px(KitGeometry.BACK_INSET_DP)
            view?.let { box.addView(it, start) }
            refresh()
        }

    /**
     * The most the text region may be high, in px (COMPOSER-EXPAND: [ComposerCap.capDp] turned into px by the owner at
     * every layout pass); the text scrolls inside past it. Null: a plain field, as every other field is (no cap, the
     * label's own padding); [Int.MAX_VALUE]: a message field with no cap. A message field is `lines x 24 + 32` dp high,
     * its [leading] and [trailing] controls stay at the bottom row, and it shows [expand] while the text is taller.
     */
    public var maxTextPx: Int? = null
        set(px) {
            if (field == px) return
            field = px
            refresh()
        }

    /**
     * The expand glyph (a 48 x 48 dp target, COMPOSER-EXPAND): at the text region's top-right, its right edge on the
     * field's right edge, below the [topRow]. It shows only while the text is taller than [maxTextPx] and the field is
     * not [editing]; the right 96 dp of every text line are free, so it re-wraps nothing. Null: none.
     */
    public var expand: View? = null
        set(view) {
            if (field === view) return
            field?.let { box.removeView(it) }
            field = view
            val size = style.px(KitGeometry.BACK_BUTTON_DP)
            view?.let { box.addView(it, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END)) }
            refresh()
        }

    /**
     * True while the field fills the full-screen message editor: no cap, 16 dp side padding, the text above the bottom
     * 56 dp row that holds [leading] and [trailing], and the field takes the height its parent gives it. Its outline is
     * the 1 dp `outline` hairline also while focused (approved sheet 2 frame 7); only [active] draws the 2 dp `accent`.
     */
    public var editing: Boolean = false
        set(on) {
            if (field == on) return
            field = on
            val fill = if (on) 0 else WRAP
            val weight = if (on) 1f else 0f
            frame.layoutParams = LayoutParams(MATCH, fill, weight)
            box.layoutParams = LayoutParams(MATCH, fill, weight)
            requestLayout()
            refresh()
        }

    /**
     * A row inside the field above the text (the chat composer's pending files, attachments sheet 1 frame 4): the
     * outline encloses it, the text row with [leading] and [trailing] stays below it unchanged. The owner sets the
     * row's height and shows or hides it (`GONE`: the field is as without it). Null: none.
     */
    public var topRow: View? = null
        set(view) {
            topSlot.removeAllViews()
            field = view
            view?.let { topSlot.addView(it, FrameLayout.LayoutParams(MATCH, WRAP)) }
        }

    init {
        orientation = VERTICAL
        input.id = View.generateViewId()
        if (sensitive) {
            // SEC T1.382b S-6: the id would put the text into the bundle of the activity's instance state
            input.isSaveEnabled = false
            input.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            input.importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO
        }
        labelView.text = label
        labelView.labelFor = input.id
        labelView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO // the input carries it as its name
        style.format(input, Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.onSurface)
        // the input is the whole box: a FrameLayout of wrapped height does not stretch a MATCH child to its minimum
        input.minHeight = style.px(KitGeometry.FIELD_MIN_DP)
        input.background = null
        input.setOnFocusChangeListener { _, _ -> refresh() }
        // the text's own height is known after each layout: the expand glyph follows it
        input.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> showExpand() }
        input.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence?,
                    start: Int,
                    before: Int,
                    count: Int,
                ) = Unit

                override fun afterTextChanged(s: Editable?) {
                    refresh()
                    onChange?.invoke(value)
                }
            },
        )
        ViewCompat.setAccessibilityDelegate(input, inputDelegate())
        box.minimumHeight = style.px(KitGeometry.FIELD_MIN_DP)
        box.addView(input, FrameLayout.LayoutParams(MATCH, MATCH))
        box.addView(labelView, FrameLayout.LayoutParams(WRAP, WRAP))
        val icon = style.px(KitGeometry.ICON_DP)
        val end = FrameLayout.LayoutParams(icon, icon, Gravity.END or Gravity.CENTER_VERTICAL)
        end.marginEnd = style.px(KitGeometry.FIELD_SIDE_DP)
        box.addView(errorGlyph, end)
        frame.addView(topSlot, LayoutParams(MATCH, WRAP))
        frame.addView(box, LayoutParams(MATCH, WRAP))
        addView(frame, LayoutParams(MATCH, WRAP))
        val under = LayoutParams(MATCH, WRAP)
        under.topMargin = style.px(KitGeometry.ERROR_GAP_DP)
        under.marginStart = style.px(KitGeometry.FIELD_SIDE_DP)
        addView(errorView, under)
        refresh()
    }

    /** A [sensitive] field saves nothing into the instance state, neither its text nor any other state of its views. */
    override fun dispatchSaveInstanceState(container: SparseArray<Parcelable>) {
        if (!sensitive) super.dispatchSaveInstanceState(container)
    }

    /** Draws the state: the `surface` fill, outline, label as body or caption, error glyph and text. */
    private fun refresh() {
        val focused = input.hasFocus()
        val floats = floatingLabel && labelFloats(focused, input.text)
        val edge = fieldEdge((focused && !editing) || active, error != null, style.night, composerLook && !active)
        frame.background =
            GradientDrawable().apply {
                cornerRadius = style.px(KitGeometry.FIELD_RADIUS_DP).toFloat()
                setColor(style.surface)
                setStroke(style.px(edge.widthDp), edge.colour)
            }
        placeLabel(floats)
        fitText()
        labelView.visibility = if (floatingLabel || input.text.isEmpty()) VISIBLE else INVISIBLE
        errorGlyph.visibility = if (error != null) VISIBLE else GONE
        errorView.visibility = if (error != null) VISIBLE else GONE
        errorView.text = error
    }

    /**
     * A message field ([maxTextPx] set): the text region stops at the cap and scrolls inside, the controls sit in the
     * bottom row, the [expand] glyph shows while the text is taller than the cap. Only a changed value is written:
     * the setters ask for another layout pass, and a pass that writes the same value again would never end.
     */
    private fun fitText() {
        val cap = maxTextPx // a plain field (null) keeps whatever height rule its owner gave the input
        if (cap != null) {
            val wanted = if (editing) Int.MAX_VALUE else cap
            if (input.maxHeight != wanted) input.maxHeight = wanted
        }
        anchor(leading, Gravity.START)
        anchor(trailing, Gravity.END)
        showExpand()
    }

    /** A message field's 48 dp control sits in its bottom 56 dp row (4 dp up); any other field's is centred. */
    private fun anchor(
        control: View?,
        edge: Int,
    ) {
        val view = control ?: return
        val params = view.layoutParams as? FrameLayout.LayoutParams ?: return
        val down = maxTextPx != null
        val gravity = edge or (if (down) Gravity.BOTTOM else Gravity.CENTER_VERTICAL)
        val inset = if (down) style.px(KitGeometry.BACK_INSET_DP) else 0
        if (params.gravity != gravity || params.bottomMargin != inset) {
            params.gravity = gravity
            params.bottomMargin = inset
            view.layoutParams = params
        }
    }

    private fun showExpand() {
        val glyph = expand ?: return
        val cap = maxTextPx
        val text = input.layout?.let { it.height + input.paddingTop + input.paddingBottom } ?: 0
        val tall = !editing && cap != null && cap != Int.MAX_VALUE && text > cap
        val now = if (tall) VISIBLE else GONE
        if (glyph.visibility != now) glyph.visibility = now
    }

    private fun placeLabel(floats: Boolean) {
        val pad = style.px(KitGeometry.BUTTON_GAP_DP)
        val message = maxTextPx != null
        val rise = if (message) style.px(ComposerCap.VERTICAL_DP) / 2 else pad // a message field: lines x 24 + 32
        val start = padInput(floats, message, rise)
        val top = floats || message
        input.gravity = (if (top) Gravity.TOP else Gravity.CENTER_VERTICAL) or Gravity.START
        val params = labelView.layoutParams as FrameLayout.LayoutParams
        params.gravity = (if (top) Gravity.TOP else Gravity.CENTER_VERTICAL) or Gravity.START
        params.marginStart = start
        params.topMargin =
            when {
                message -> rise
                floats -> pad
                else -> 0
            }
        labelView.layoutParams = params
        if (floats) {
            style.format(labelView, Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, style.muted)
        } else {
            style.format(labelView, Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.muted)
        }
    }

    /** The text's padding: the side, the slots, a floating label, the message field's rows; returns its start. */
    private fun padInput(
        floats: Boolean,
        message: Boolean,
        rise: Int,
    ): Int {
        val side = style.px(KitGeometry.FIELD_SIDE_DP)
        val pad = style.px(KitGeometry.BUTTON_GAP_DP)
        val caption = style.spPx(Type.Phone.CAPTION_LINE_SP)
        val glyph = if (error != null) style.px(KitGeometry.ICON_DP + KitGeometry.ICON_GAP_DP) else 0
        val slot = style.px(KitGeometry.BACK_BUTTON_DP) * (trailingSlots - 1)
        val trail =
            if (trailing != null) style.px(KitGeometry.BACK_BUTTON_DP + KitGeometry.BACK_INSET_DP) - side + slot else 0
        val lead = if (floats) caption else 0
        val start =
            if (leading != null && !editing) style.px(KitGeometry.BACK_BUTTON_DP + KitGeometry.BACK_INSET_DP) else side
        val end = if (editing) side else side + maxOf(glyph, trail)
        val under = if (editing) style.px(KitGeometry.FIELD_MIN_DP) else rise + lastLineGap(message) // the editor's row
        val above = if (message) rise else pad + lead
        input.setPadding(start, above, end, under)
        return start
    }

    /** The line height adds no spacing under the last line: a message field adds it, so n lines are n x 24 + 32. */
    private fun lastLineGap(message: Boolean): Int =
        if (message) (input.lineHeight - input.paint.getFontMetricsInt(null)).coerceAtLeast(0) else 0

    private fun inputDelegate() =
        object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.setLabeledBy(labelView)
                error?.let {
                    info.isContentInvalid = true
                    info.error = it
                }
            }
        }
}
