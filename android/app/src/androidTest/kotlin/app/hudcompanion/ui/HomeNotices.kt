// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.ui.pages.HomePage

/**
 * T1.263b r2 (operator 2026-11-09: no notices on Home - no "in the case", "charging", "not connected", reason or
 * "needs a glasses check" line): every SHOWN text of the Home page that is not inside a quick-row control (Brightness,
 * Silent mode, Screen position) and is not the glasses tile's state line or one of its battery lines. Empty = no
 * notice line anywhere, under the quick row or in the tile. The banner slot (T1.383b, 10-phone-screens 7.1) is the one
 * place for a link problem and is not a notice line; its words are held by HomeBannersInstrumentedTest. A navigation
 * row (a kit [ListRow] with a chevron in a [Card], e.g. T1.264b's `To-do list` row to PD-07) names a page, not a
 * state, and is not a notice line either; a row without a chevron still counts. A plugin tile's title names its page
 * too; any other text in a plugin tile counts. Call on the main thread.
 */
internal fun homeNotices(home: HomePage): List<String> {
    val controls = setOf<View>(home.quickRow.slider, home.quickRow.silent, home.quickRow.position)
    val tileTexts =
        setOf<View>(home.tile.stateView) + home.tile.lineViews + home.pluginTiles.map { it.titleView }
    val rows = home.frame.scroll.all<ListRow>()
    val pageRows = rows.filter { it.chevronView != null && it.parent is Card }
    val skipped = controls + tileTexts + home.banner + pageRows
    val found = mutableListOf<String>()

    fun walk(view: View) {
        if (!view.isShown || view in skipped) return
        if (view is TextView && view.text.isNotBlank()) found += view.text.toString()
        if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
    }
    walk(home.frame.scroll)
    return found
}
