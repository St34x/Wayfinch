// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.hudcompanion.R
import app.hudcompanion.conversation.EditorFront
import app.hudcompanion.shell.kit.AppBarAction
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/**
 * The full-screen message editor of the chat composer (COMPOSER-EXPAND, layout A, operator 2026-11-22 13:13): a layer
 * of the activity's content, so it also covers the bottom bar, built from the kit's own [PageFrame] (the app bar with
 * the title `Message <agent>` and ONE end action, the collapse glyph) with the composer's ONE [KitField] moved into
 * it: the same `EditText`, so the text, the selection, an IME composing span and a running dictation's span are the
 * very same objects before and after (no copy). The field is 8 dp under the bar and above the keyboard, 16 dp from
 * the sides; its attach, mic and Send stay in its bottom row. Nothing is animated. Opening and closing never touch
 * the keyboard: up stays up, down stays down. At most one editor exists ([open] while one is open does nothing); the
 * system Back, the collapse glyph, Send ([close] from the owner) and a detach of the page close it, and none of them
 * discards the text. [EditorFront] tells the reply notifier the chat is not in front while it is open. [trace] gets
 * counts only, never a word of the text (spec section 10): `composer: expand lines=<n>` and `composer: collapse`.
 */
internal class AssistantEditor(
    private val context: Context,
    private val style: KitStyle,
    private val trace: (String) -> Unit = {},
) {
    /** Called after the editor closed and the field is back in the composer (whatever closed it). */
    var onCollapse: () -> Unit = {}

    private var page: PageFrame? = null
    private var field: KitField? = null
    private var home: ViewGroup? = null
    private var homeIndex = 0
    private var homeParams: ViewGroup.LayoutParams? = null
    private val back = OnBackInvokedCallback { close() }

    /** True while the editor is shown. */
    val isOpen: Boolean get() = page != null

    /** Moves [field] out of [home] into the editor titled [title]; one editor at most. */
    fun open(
        field: KitField,
        home: ViewGroup,
        title: CharSequence,
    ) {
        val activity = context as? Activity ?: return
        val host = activity.findViewById<ViewGroup>(android.R.id.content)
        if (page != null || host == null) return
        val keyboard = keyboardUp(field)
        val from = field.input.selectionStart
        val to = field.input.selectionEnd
        this.field = field
        this.home = home
        homeIndex = home.indexOfChild(field)
        homeParams = field.layoutParams
        home.removeView(field)
        field.editing = true
        val collapse = AppBarAction(KitGlyph.COLLAPSE, collapseName()) { close() }
        val shown = PageFrame(context, style, title, action = collapse)
        shown.scroll.visibility = View.GONE
        val side = style.px(AssistantGeometry.MARGIN_DP)
        val gap = style.px(AssistantGeometry.COMPOSER_BOTTOM_DP)
        shown.addView(field, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { setMargins(side, gap, side, gap) })
        host.addView(shown, FrameLayout.LayoutParams(MATCH, MATCH))
        shown.requestApplyInsets() // a layer added after the last insets pass: the IME and bar insets reach it now
        page = shown
        EditorFront.open = true
        activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, back)
        settle(field, from, to, keyboard)
        trace("composer: expand lines=${field.input.lineCount}")
    }

    /** Puts the field back into the composer and removes the editor (collapse, Back, Send, a detach of the page). */
    fun close() {
        val shown = page ?: return
        val field = field ?: return
        val activity = context as? Activity
        val keyboard = keyboardUp(field)
        val from = field.input.selectionStart
        val to = field.input.selectionEnd
        page = null
        EditorFront.open = false
        activity?.onBackInvokedDispatcher?.unregisterOnBackInvokedCallback(back)
        shown.removeView(field)
        (shown.parent as? ViewGroup)?.removeView(shown)
        field.editing = false
        home?.addView(field, homeIndex, homeParams)
        settle(field, from, to, keyboard)
        trace("composer: collapse")
        onCollapse()
    }

    /** Focus in the field, the selection as it was, the keyboard as it was (a moved view loses both). */
    private fun settle(
        field: KitField,
        from: Int,
        to: Int,
        keyboard: Boolean,
    ) {
        val input = field.input
        input.requestFocus()
        val length = input.text.length
        if (from in 0..length && to in 0..length) input.setSelection(from, to)
        if (keyboard) {
            input.post { context.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, 0) }
        }
    }

    private fun keyboardUp(field: View): Boolean =
        ViewCompat.getRootWindowInsets(field)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun collapseName(): String = context.getString(R.string.app_assistant_collapse)
}
