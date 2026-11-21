// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The page frame (PS §2): the [AppBar] on top, fixed, and below it a [ScrollView] that holds the page's blocks, so
 * every content area scrolls (H-29). The frame keeps its content inside the status bar, display cutout, navigation bar
 * and keyboard insets, and fills the window with `background`. Blocks sit 16 dp from the left and right edge, 16 dp
 * below the app bar or the block before; a [SectionHeader] sits 24 dp above and 8 dp below. Pass the frame to
 * `setContentView(...)`.
 */
@Suppress("TooManyFunctions", "LongParameterList") // reason: one frame owns every block kind; its bar takes 2 actions
public class PageFrame(
    context: Context,
    private val style: KitStyle,
    title: CharSequence,
    onBack: (() -> Unit)? = null,
    action: AppBarAction? = null,
) : LinearLayout(context) {
    public val appBar: AppBar = AppBar(context, style, title, onBack, action)
    public val scroll: ScrollView = ScrollView(context)
    private val column = LinearLayout(context).apply { orientation = VERTICAL }
    private var afterHeader = false
    private var actionArea: KitActionArea? = null

    /** The bar under the app bar while [showProgress] has one, else null. */
    public var progress: KitProgressBar? = null
        private set

    init {
        orientation = VERTICAL
        setBackgroundColor(style.background)
        addView(appBar, LayoutParams(MATCH, WRAP))
        column.setPadding(0, 0, 0, style.px(KitGeometry.BETWEEN_GROUPS_DP))
        scroll.addView(column, FrameLayout.LayoutParams(MATCH, WRAP))
        scroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            appBar.raised = KitGeometry.barRaised(scrollY)
            markScrolledUnder()
        }
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> markScrolledUnder() }
        addView(scroll, LayoutParams(MATCH, 0, 1f))
        setOnApplyWindowInsetsListener { view, insets -> view.fitInsets(insets) }
    }

    /** Shows a [KitProgressBar] named [description] directly under the app bar, or hides it (null). */
    public fun showProgress(description: CharSequence?) {
        progress?.let { removeView(it) }
        progress = description?.let { KitProgressBar(context, style, it) }
        progress?.let { addView(it, indexOfChild(appBar) + 1, it.layoutParams) }
    }

    /** Fixes [area] below the scroll area, inside the navigation and keyboard insets; its top line follows scroll. */
    public fun setActionArea(area: KitActionArea) {
        actionArea?.let { removeView(it) }
        actionArea = area
        addView(area, LayoutParams(MATCH, WRAP))
        markScrolledUnder()
    }

    private fun markScrolledUnder() {
        actionArea?.scrolledUnder = scroll.canScrollVertically(1)
    }

    /** Puts the snackbar [host] below the scroll area and above the action area (and the navigation inset). */
    public fun setSnackbarHost(host: KitSnackbarHost) {
        addView(host, indexOfChild(scroll) + 1, LayoutParams(MATCH, WRAP))
    }

    /** Adds a block (a [Card], a banner) below the previous one. */
    public fun addBlock(block: View) {
        val gap = if (afterHeader) KitGeometry.SECTION_BELOW_DP else KitGeometry.BETWEEN_GROUPS_DP
        place(block, gap)
        afterHeader = false
    }

    /**
     * Adds a full-width [band] below the previous block: no side margins, no gap above, so it paints from edge to
     * edge (the Home mirror zone, T1.263b); the band keeps its content off the edges itself.
     */
    public fun addBand(band: View) {
        column.addView(band, LayoutParams(MATCH, WRAP))
        afterHeader = false
    }

    /** Adds a [SectionHeader] with the page's section spacing. */
    public fun addSection(text: CharSequence) {
        val above = if (column.childCount == 0) KitGeometry.BETWEEN_GROUPS_DP else KitGeometry.SECTION_ABOVE_DP
        place(SectionHeader(context, style, text), above)
        afterHeader = true
    }

    /** Adds a [SectionFooter] with [text] [KitGeometry.SECTION_BELOW_DP] below the card before it. */
    public fun addFooter(text: CharSequence) {
        place(SectionFooter(context, style, text), KitGeometry.SECTION_BELOW_DP)
        afterHeader = false
    }

    /** Adds each of [sections]: its header (if any), its card of rows and its footer line (if any), in order. */
    public fun addSettings(sections: List<SettingsSection>) {
        sections.forEach { section ->
            section.header?.let { addSection(it) }
            addBlock(section.card(context, style))
            section.footer?.let { addFooter(it) }
        }
    }

    private fun place(
        view: View,
        topDp: Int,
    ) {
        val params = LayoutParams(MATCH, WRAP)
        params.setMargins(
            style.px(KitGeometry.SCREEN_MARGIN_DP),
            style.px(topDp),
            style.px(KitGeometry.SCREEN_MARGIN_DP),
            0,
        )
        column.addView(view, params)
    }

    private fun View.fitInsets(insets: WindowInsets): WindowInsets {
        val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        val bars = insets.getInsets(types)
        setPadding(bars.left, bars.top, bars.right, bars.bottom)
        return WindowInsets.CONSUMED
    }
}
