// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.view.View
import android.widget.LinearLayout

/**
 * T1.456: puts [gapDp] (a token value, see [DiagnosticLayout]) between the children of a plain View column, as a top
 * margin on every child but the first. The column keeps its own side padding and the insets of `fitSystemBars()`.
 */
internal fun LinearLayout.spaceChildren(gapDp: Int) {
    val gap = (gapDp * resources.displayMetrics.density).toInt()
    val fill = LinearLayout.LayoutParams.MATCH_PARENT
    val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
    for (i in 1 until childCount) {
        val child: View = getChildAt(i)
        val params = (child.layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(fill, wrap)
        params.topMargin = gap
        child.layoutParams = params
    }
}
