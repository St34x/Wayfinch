// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Walks a view tree on the main thread and returns what the user can touch or read, in dp from the window's top-left
 * corner. Included: every shown view that is clickable, long-clickable or an [EditText] (a TARGET, its whole view
 * bounds, padding included, as the platform hit area), and every shown [TextView] with text (TEXT, for the margin).
 * Not included: a selectable text that is not a control (a long press selects text; it is content, not a button), a
 * view with no size, and everything under a view that is not VISIBLE.
 */
object ViewTreeBoxes {
    fun collect(
        root: View,
        window: View,
    ): List<Box> {
        val origin = IntArray(2).also { window.getLocationOnScreen(it) }
        val density = root.resources.displayMetrics.density
        val boxes = mutableListOf<Box>()
        walk(root, Frame(origin, density, scrolls = false), boxes)
        return boxes
    }

    private class Frame(
        val origin: IntArray,
        val density: Float,
        val scrolls: Boolean,
    )

    private fun walk(
        view: View,
        frame: Frame,
        out: MutableList<Box>,
    ) {
        if (view.visibility != View.VISIBLE || view.alpha == 0f) return
        box(view, frame)?.let { out += it }
        if (view !is ViewGroup) return
        val inner = if (view.isScrollContainer()) Frame(frame.origin, frame.density, scrolls = true) else frame
        (0 until view.childCount).forEach { walk(view.getChildAt(it), inner, out) }
    }

    private fun box(
        view: View,
        frame: Frame,
    ): Box? {
        val kind = kindOf(view) ?: return null
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        val left = (at[0] - frame.origin[0]) / frame.density
        val top = (at[1] - frame.origin[1]) / frame.density
        return Box(
            name = nameOf(view),
            left = left,
            top = top,
            right = left + view.width / frame.density,
            bottom = top + view.height / frame.density,
            kind = kind,
            scrolls = frame.scrolls,
            textCut = isCut(view),
        )
    }

    private fun kindOf(view: View): Box.Kind? =
        when {
            view.width == 0 || view.height == 0 -> null
            isTarget(view) -> Box.Kind.TARGET
            view is TextView && view.text.isNotEmpty() -> Box.Kind.TEXT
            else -> null
        }

    private fun isTarget(view: View): Boolean {
        if (view is EditText) return true
        val selectableText = view is TextView && view.isTextSelectable
        return (view.isClickable || view.isLongClickable) && !selectableText
    }

    private fun View.isScrollContainer(): Boolean =
        this is ScrollView || this is HorizontalScrollView || this is AbsListView ||
            javaClass.name.endsWith("RecyclerView")

    /** The text is laid out taller than the room its view leaves it: the last lines are not drawn. */
    private fun isCut(view: View): Boolean {
        val layout = (view as? TextView)?.takeUnless { it is EditText }?.layout ?: return false
        val room = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
        return layout.height > room + CUT_SLACK_PX
    }

    private fun nameOf(view: View): String {
        val label =
            (view as? TextView)?.text?.toString()?.take(NAME_CHARS)
                ?: view.contentDescription?.toString()?.take(NAME_CHARS)
        return view.javaClass.simpleName + label?.let { "[${it.replace('\n', ' ')}]" }.orEmpty()
    }

    private const val NAME_CHARS = 28
    private const val CUT_SLACK_PX = 2
}
