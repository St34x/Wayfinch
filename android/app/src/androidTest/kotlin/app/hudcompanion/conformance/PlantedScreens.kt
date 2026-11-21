// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conformance

import android.content.Context
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.hudcompanion.shell.fitSystemBars

/**
 * Screens built for the harness' own tests: [clean] follows the rules of `10-phone-screens.md` section 2 (16 dp
 * margin, 48 dp buttons, 8 dp between them) and each other builder breaks exactly one rule.
 */
internal class PlantedScreens(
    private val context: Context,
) {
    private val density = context.resources.displayMetrics.density

    private fun dp(value: Int): Int = (value * density).toInt()

    /** A button at least 48 dp high that grows with its text; with [heightDp] a fixed, shorter height. */
    fun button(
        label: String,
        heightDp: Int? = null,
    ): Button =
        Button(context).apply {
            text = label
            val minimum = if (heightDp == null) dp(BUTTON_DP) else 0 // else the style lifts it back to 48 dp
            minHeight = minimum
            minimumHeight = minimum
            val height = if (heightDp == null) LinearLayout.LayoutParams.WRAP_CONTENT else dp(heightDp)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
        }

    private fun gapAfter(
        view: View,
        gapDp: Int,
    ): View = view.also { (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(gapDp) }

    fun column(
        paddingDp: Int,
        vararg children: View,
    ): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
            children.forEach { addView(it) }
        }

    private fun title(): TextView = TextView(context).apply { text = "Planted screen" }

    /** 16 dp margin, two 48 dp buttons 8 dp apart. */
    fun clean(): View = column(MARGIN_DP, title(), gapAfter(button("First"), GAP_DP), button("Second")).fitSystemBars()

    /** A 40 dp button. */
    fun shortButton(): View = column(MARGIN_DP, title(), button("Small", heightDp = SHORT_DP)).fitSystemBars()

    /** Two 48 dp buttons [gapDp] apart. */
    fun twoButtons(gapDp: Int): View =
        column(MARGIN_DP, title(), gapAfter(button("First"), gapDp), button("Second")).fitSystemBars()

    /** The clean screen padded by [paddingDp]. */
    fun padded(paddingDp: Int): View =
        column(paddingDp, title(), gapAfter(button("First"), GAP_DP), button("Second")).fitSystemBars()

    /**
     * [count] buttons in a plain column or, with [scrolling], in a scroll view. The buttons have a fixed 48 dp height:
     * a wrapping button in a plain column is squeezed by the column to what is left of the window and never leaves it.
     */
    fun longList(
        count: Int,
        scrolling: Boolean,
    ): View {
        val buttons = (1..count).map { gapAfter(button("Row $it", heightDp = BUTTON_DP), GAP_DP) }.toTypedArray()
        val column = column(MARGIN_DP, *buttons)
        return (if (scrolling) ScrollView(context).apply { addView(column) } else column).fitSystemBars()
    }

    /** A two-line text in a view 10 dp high. */
    fun cutText(): View =
        column(
            MARGIN_DP,
            TextView(context).apply {
                text = "first line\nsecond line"
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(CUT_DP))
            },
        ).fitSystemBars()

    companion object {
        const val BUTTON_DP = 48
        const val SHORT_DP = 40
        const val GAP_DP = 8
        const val MARGIN_DP = 16
        private const val CUT_DP = 10
    }
}
