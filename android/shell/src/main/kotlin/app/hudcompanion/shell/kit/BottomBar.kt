// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.CollectionItemInfoCompat
import app.hudcompanion.shell.R
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.Type

/**
 * The shell's bottom bar (PS-20, T1.382b): `surface` with a 1 dp `outline_variant` top line, no elevation, one equal
 * cell per [Tab] across the whole width, each cell [KitGeometry.BOTTOM_BAR_DP] high and the whole cell the target.
 * The 24 dp icon sits centred; the selected cell draws its glyph filled in `accent` (a shape change), the others as
 * outlines in `on_surface`. Icons only by default (10-OPEN-1): the tab name is the cell's content description and its
 * long-press tooltip; [labels] adds it under the icon in `caption` (the one flag). The cells follow the layout
 * direction (right to left in an RTL locale). The bottom padding is the navigation inset, set by the screen.
 * Screen readers get the platform collection semantics: the bar is a one-row, single-selection collection of the tabs
 * and each cell a "Tab" at its position, so TalkBack says "Home, Tab, 1 of 4, selected".
 */
public class BottomBar(
    context: Context,
    private val style: KitStyle,
    private val tabs: List<Tab>,
    onTap: (Int) -> Unit,
) : LinearLayout(context) {
    /** One destination: its user-visible [name] (from a string resource) and its [glyph]. */
    public class Tab(
        public val name: CharSequence,
        public val glyph: TabGlyph,
    )

    /** The tab glyphs of the kit. */
    public enum class TabGlyph(
        internal val glyph: KitGlyph,
    ) {
        HOME(KitGlyph.HOME),
        ASSISTANT(KitGlyph.BIRD),
        PLUGINS(KitGlyph.PLUGINS),
        SETTINGS(KitGlyph.SETTINGS),
    }

    /** The cells in tab order (the targets a test or a screen reader sees). */
    public val cells: List<LinearLayout> = tabs.indices.map { cell(it, onTap) }

    /** 10-OPEN-1, the one flag: the tab names under the icons too (false: icons only). */
    public var labels: Boolean = false
        set(value) {
            field = value
            refill()
        }

    /** The index of the selected tab; -1 selects none. */
    public var selected: Int = -1
        set(value) {
            field = value
            refill()
        }

    init {
        orientation = HORIZONTAL
        val line = style.px(Stroke.Phone.HAIRLINE_DP)
        background =
            LayerDrawable(arrayOf(ColorDrawable(style.outlineVariant), ColorDrawable(style.surface))).apply {
                setLayerInset(1, 0, line, 0, 0)
            }
        ViewCompat.setAccessibilityDelegate(this, barDelegate())
        cells.forEach { addView(it, LayoutParams(0, WRAP, 1f)) }
        selected = 0
    }

    private fun cell(
        index: Int,
        onTap: (Int) -> Unit,
    ): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = style.px(KitGeometry.BOTTOM_BAR_DP)
            contentDescription = tabs[index].name
            tooltipText = tabs[index].name
            isClickable = true
            isFocusable = true
            background = style.ripple()
            foreground = style.focusRing(0f)
            setOnClickListener { onTap(index) }
            ViewCompat.setAccessibilityDelegate(this, tabDelegate(index))
        }

    /** TalkBack: the bar is a one-row collection of [Tab]s with one selected, each cell a "Tab" at its position. */
    private fun barDelegate() =
        object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.setCollectionInfo(
                    CollectionInfoCompat.obtain(1, tabs.size, false, CollectionInfoCompat.SELECTION_MODE_SINGLE),
                )
            }
        }

    private fun tabDelegate(index: Int) =
        object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: AccessibilityNodeInfoCompat,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.roleDescription = context.getString(R.string.kit_role_tab)
                info.setCollectionItemInfo(CollectionItemInfoCompat.obtain(0, 1, index, 1, false, index == selected))
            }
        }

    private fun refill() = cells.forEachIndexed { i, cell -> fill(cell, tabs[i], i == selected) }

    /** Puts the glyph (filled when [on]) and the optional label into [cell]; the selected state is announced. */
    private fun fill(
        cell: LinearLayout,
        tab: Tab,
        on: Boolean,
    ) {
        cell.removeAllViews()
        cell.isSelected = on
        val colour = if (on) style.accent else style.onSurface
        val glyph = GlyphView(context, style, tab.glyph.glyph, colour).apply { filled = on }
        cell.addView(glyph, LayoutParams(WRAP, WRAP))
        if (!labels) return
        val label = style.text(Type.Phone.CAPTION_SP, Type.Phone.CAPTION_LINE_SP, colour)
        label.text = tab.name
        label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        cell.addView(label, LayoutParams(WRAP, WRAP))
    }
}
