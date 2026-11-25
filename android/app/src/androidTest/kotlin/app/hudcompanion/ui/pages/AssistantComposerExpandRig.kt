// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import app.hudcompanion.shell.kit.KitStyle

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/**
 * The composer's real views in a bare host, measured and laid out as the page does (COMPOSER-EXPAND, emulator, no
 * glasses, no link): [settle] runs the layout passes the page's listener would, with [AssistantComposer.fit] before
 * each (offscreen views get no second traversal of their own). The room is the space between the app bar and the
 * keyboard.
 */
internal class AssistantComposerExpandRig(
    private val target: Context,
) {
    val style = KitStyle(target)
    val composer = AssistantComposer(target, style, AssistantViews(target, style))
    private val host =
        FrameLayout(target).apply {
            addView(
                composer.view,
                FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
        }
    private val density = target.resources.displayMetrics.density

    /** [dp] in pixels. */
    fun px(dp: Int): Int = (dp * density).toInt()

    /** [px] in dp, rounded. */
    fun dp(px: Int): Int = Math.round(px / density)

    /** Measures and lays the composer out for a [widthDp] wide screen with [roomDp] above the keyboard. */
    fun settle(
        widthDp: Int = REFERENCE_WIDTH_DP,
        roomDp: Int = REFERENCE_ROOM_DP,
    ) {
        repeat(PASSES) {
            composer.fit(px(roomDp))
            host.measure(
                View.MeasureSpec.makeMeasureSpec(px(widthDp), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(px(roomDp), View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, host.measuredWidth, host.measuredHeight)
        }
    }

    /** [lines] text lines (explicit line breaks, so the count does not depend on wrapping). */
    fun type(lines: Int) {
        composer.entry.input.setText(List(lines) { "line $it" }.joinToString("\n"))
    }

    /** The expand glyph's button, found by its accessible name. */
    fun expandButton(name: String): View? {
        val found = ArrayList<View>()
        composer.view.findViewsWithText(found, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return found.singleOrNull()
    }

    companion object {
        const val REFERENCE_WIDTH_DP = 412
        const val REFERENCE_ROOM_DP = 519 // spec section 4: the reference phone, keyboard up
        private const val PASSES = 3
    }
}
