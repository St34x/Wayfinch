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

/** Error beats focus beats rest: 2 dp `critical`, 2 dp `accent`, else 1 dp `outline` (design system 4.8). */
internal fun fieldEdge(
    focused: Boolean,
    hasError: Boolean,
    night: Boolean,
): FieldEdge =
    when {
        hasError -> FieldEdge(Stroke.Phone.MEDIUM_DP, KitColours.of(Role.CRITICAL, night))
        focused -> FieldEdge(Stroke.Phone.MEDIUM_DP, KitColours.of(Role.ACCENT, night))
        else -> FieldEdge(Stroke.Phone.HAIRLINE_DP, KitColours.of(Role.OUTLINE, night))
    }

/** The label sits inside the field as body text while the field is empty and unfocused, else floats as a caption. */
internal fun labelFloats(
    focused: Boolean,
    value: CharSequence,
): Boolean = focused || value.isNotEmpty()

/**
 * An outlined text field (PS §2): at least 56 dp high, radius 12, 16 dp side padding, the whole box is the target
 * ([input]). The label is inside as body text and floats as a caption once the field is focused or filled. Focused =
 * 2 dp `accent`; [error] = 2 dp `critical`, a 24 dp warning glyph at the end and the error text (4 dp below, from x 32
 * of a 16 dp screen margin). TalkBack reads the label as the name of the input (`labelFor`) and the error as its
 * error. [onChange] gets every new text. A [sensitive] field (the enrolment paste field: a token or pairing code) stays
 * out of the saved instance state, which the system holds across process death, and of autofill and content capture;
 * it is off by default.
 */
public class KitField(
    context: Context,
    private val style: KitStyle,
    label: CharSequence,
    private val sensitive: Boolean = false,
) : LinearLayout(context) {
    public val input: EditText = EditText(context)
    public val labelView: TextView = TextView(context)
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

    /**
     * A 48 dp control inside the field's end (the chat composer's Send, mockup v2: no panel behind the input), 4 dp
     * from the edge; the text stops before it. Null: none.
     */
    public var trailing: View? = null
        set(view) {
            field?.let { box.removeView(it) }
            field = view
            val size = style.px(KitGeometry.BACK_BUTTON_DP)
            val end = FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL)
            end.marginEnd = style.px(KitGeometry.BACK_INSET_DP)
            view?.let { box.addView(it, end) }
            refresh()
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
        addView(box, LayoutParams(MATCH, WRAP))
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

    /** Draws the state: outline, label as body or caption, error glyph and text. */
    private fun refresh() {
        val focused = input.hasFocus()
        val floats = floatingLabel && labelFloats(focused, input.text)
        val edge = fieldEdge(focused, error != null, style.night)
        box.background =
            GradientDrawable().apply {
                cornerRadius = style.px(KitGeometry.FIELD_RADIUS_DP).toFloat()
                setStroke(style.px(edge.widthDp), edge.colour)
            }
        placeLabel(floats)
        labelView.visibility = if (floatingLabel || input.text.isEmpty()) VISIBLE else INVISIBLE
        errorGlyph.visibility = if (error != null) VISIBLE else GONE
        errorView.visibility = if (error != null) VISIBLE else GONE
        errorView.text = error
    }

    private fun placeLabel(floats: Boolean) {
        val side = style.px(KitGeometry.FIELD_SIDE_DP)
        val pad = style.px(KitGeometry.BUTTON_GAP_DP)
        val caption = style.spPx(Type.Phone.CAPTION_LINE_SP)
        val glyph = if (error != null) style.px(KitGeometry.ICON_DP + KitGeometry.ICON_GAP_DP) else 0
        val trail = if (trailing != null) style.px(KitGeometry.BACK_BUTTON_DP + KitGeometry.BACK_INSET_DP) - side else 0
        val lead = if (floats) caption else 0
        input.setPadding(side, pad + lead, side + maxOf(glyph, trail), pad)
        input.gravity = (if (floats) Gravity.TOP else Gravity.CENTER_VERTICAL) or Gravity.START
        val params = labelView.layoutParams as FrameLayout.LayoutParams
        params.gravity = (if (floats) Gravity.TOP else Gravity.CENTER_VERTICAL) or Gravity.START
        params.marginStart = side
        params.topMargin = if (floats) pad else 0
        labelView.layoutParams = params
        if (floats) {
            style.format(labelView, Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, style.muted)
        } else {
            style.format(labelView, Type.Phone.BODY_SP, Type.Phone.BODY_LINE_SP, style.muted)
        }
    }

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
