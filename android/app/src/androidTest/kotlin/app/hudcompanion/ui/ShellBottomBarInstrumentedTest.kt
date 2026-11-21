// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo.CollectionInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.boundsDp
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * T1.382b S2-1 (PS-20): the bottom bar of the shell, measured on the device. The 64 dp band ends on the navigation
 * inset (y 795..859 at the reference insets of 412 x 915, 504..568 at 360 x 640); four equal cells (103 / 90 dp), each
 * the whole target; the 24 dp icon centred at y 20..44 of the band; the selected tab drawn filled in `accent`, the
 * others as outlines in `on_surface`, every cell of the pixel glyphs as `glyphs_pixel_v6.json` has it (T1.422, the
 * Assistant tab is the finch); tab names as content description and tooltip, in bar order; mirrored in RTL; shown on
 * the top-level pages only. Planted negative: the bar moved 8 dp up -> the band test fails.
 */
class ShellBottomBarInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    private fun navInsetDp(activity: ShellActivity): Float =
        rig.onMain {
            val insets = activity.window.decorView.rootWindowInsets
            val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            insets.getInsets(types).bottom / activity.resources.displayMetrics.density
        }

    private fun near(
        want: Float,
        got: Float,
        what: String,
    ) = assertTrue("$what: want $want dp, got $got dp", abs(want - got) <= 1f)

    private fun bandEndsOnTheNavigationInset(viewport: Viewport) {
        val activity = rig.show(viewport)
        val bar = rig.onMain { rig.bar(activity).boundsDp() }
        val window = rig.onMain { activity.window.decorView.boundsDp() }
        val cell = rig.onMain { rig.bar(activity).cells[0].boundsDp() }
        near(window.bottom - navInsetDp(activity), cell.bottom, "band bottom")
        near(BAND_DP, cell.height(), "band height")
        near(bar.top, cell.top, "band top is the bar top")
        near(window.bottom, bar.bottom, "the bar's inset padding reaches the window bottom")
    }

    @Test
    fun theBandEndsOnTheNavigationInsetAt412x915() = bandEndsOnTheNavigationInset(Viewport.REFERENCE)

    @Test
    fun theBandEndsOnTheNavigationInsetAt360x640Font200() = bandEndsOnTheNavigationInset(Viewport.SMALL_200)

    private fun fourEqualCells(
        viewport: Viewport,
        width: Float,
    ) {
        val activity = rig.show(viewport)
        val cells = rig.onMain { rig.bar(activity).cells.map { it.boundsDp() } }
        assertEquals(4, cells.size)
        cells.forEachIndexed { i, c ->
            near(width, c.width(), "cell $i width")
            near(i * width, c.left, "cell $i left")
            assertTrue("cell $i is not a 48 dp target", c.height() >= TARGET_DP)
        }
    }

    @Test
    fun fourEqualCellsOf103At412() = fourEqualCells(Viewport.REFERENCE, 103f)

    @Test
    fun fourEqualCellsOf90At360() = fourEqualCells(Viewport.SMALL_200, 90f)

    @Test
    fun theIconIs24CentredInItsCellAtY20To44() {
        val activity = rig.show()
        rig.onMain {
            rig.bar(activity).cells.forEachIndexed { i, cell ->
                val c = cell.boundsDp()
                val icon = cell.getChildAt(0).boundsDp()
                near(ICON_DP, icon.width(), "icon $i width")
                near(ICON_DP, icon.height(), "icon $i height")
                near(c.centerX(), icon.centerX(), "icon $i centre")
                near(ICON_TOP_DP, icon.top - c.top, "icon $i top in the band")
            }
        }
    }

    @Test
    fun theNamesAreContentDescriptionsAndTooltipsInBarOrder() {
        val activity = rig.show()
        val cells = rig.onMain { rig.bar(activity).cells }
        val described = rig.onMain { cells.map { it.createAccessibilityNodeInfo().contentDescription.toString() } }
        assertEquals(rig.names, described)
        assertEquals(rig.names, rig.onMain { cells.map { it.tooltipText.toString() } })
        assertTrue("a cell is not clickable", rig.onMain { cells.all { it.isClickable } })
        // a long press shows the tooltip: performLongClick answers true only when something (here: the tooltip) took it
        assertTrue("a long press shows no tooltip", rig.onMain { cells.all { it.performLongClick() } })
    }

    @Test
    fun aTapSelectsTheTabAndScreenReadersHearWhichIsSelected() {
        val activity = rig.show()
        assertEquals(listOf(true, false, false, false), rig.onMain { rig.bar(activity).cells.map { it.isSelected } })
        rig.tapTab(activity, SETTINGS)
        val nodes = rig.onMain { rig.bar(activity).cells.map { it.createAccessibilityNodeInfo().isSelected } }
        assertEquals(listOf(false, false, false, true), nodes)
        assertEquals(rig.target.getString(R.string.app_settings_title), rig.title(activity))
    }

    @Test
    fun screenReadersHearATabBarOfFourWithTheSelectedOne() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        val bar = rig.bar(activity)
        val barInfo = checkNotNull(rig.onMain { bar.createAccessibilityNodeInfo().collectionInfo }) { "no collection" }
        assertEquals("rows", 1, barInfo.rowCount)
        assertEquals("columns", 4, barInfo.columnCount)
        assertEquals("selection mode", CollectionInfo.SELECTION_MODE_SINGLE, barInfo.selectionMode)
        val cells = rig.onMain { bar.cells.map { it.createAccessibilityNodeInfo() } }
        val roles = cells.map { AccessibilityNodeInfoCompat.wrap(it).roleDescription?.toString() }
        assertEquals("role", List(4) { "Tab" }, roles)
        val items = cells.map { checkNotNull(it.collectionItemInfo) { "a cell is no collection item" } }
        assertEquals("position", listOf(0, 1, 2, 3), items.map { it.columnIndex })
        assertEquals("row", listOf(0, 0, 0, 0), items.map { it.rowIndex })
        assertEquals("selected", listOf(false, false, false, true), items.map { it.isSelected })
    }

    private fun close(
        a: Int,
        b: Int,
    ): Boolean = listOf(Color::red, Color::green, Color::blue).all { abs(it(a) - it(b)) <= COLOUR_SLACK }

    /**
     * The colour of the centre pixel of [cell] (column, row) of an [n] x [n] glyph drawn in [icon]: a cell is
     * floor(box px / n) whole pixels and the grid is centred in the box (spec 10 section 2 "Icons").
     */
    private fun cellPixel(
        shot: Bitmap,
        icon: View,
        n: Int,
        cell: Pair<Int, Int>,
    ): Int {
        val side = maxOf(1, icon.width / n)
        val origin = (icon.width - side * n) / 2
        val d = icon.resources.displayMetrics.density
        val centre = { i: Int -> (origin + i * side + side / 2 + HALF_PX) / d }
        return rig.pages.pixel(shot, icon, centre(cell.first), centre(cell.second))
    }

    /**
     * The cells that miss with tab [selected] chosen, for [tabs]: every cell of the 16 x 16 grid at its centre pixel,
     * inked ('#' in [TabGlyphCells]) in `accent` (the chosen tab, its filled form) or `on_surface` (the others, their
     * outline form), otherwise the bar's `surface`.
     */
    private fun misses(
        activity: ShellActivity,
        selected: Int,
        tabs: List<Int>,
    ): List<String> {
        rig.tapTab(activity, selected)
        val style = KitStyle(activity)
        val shot = rig.pages.screenshot()
        return rig.onMain {
            tabs.flatMap { i ->
                val icon = rig.bar(activity).cells[i].getChildAt(0)
                val on = i == selected
                val grid = (if (on) TabGlyphCells.FILLED else TabGlyphCells.OUTLINE)[i]
                val ink = if (on) style.accent else style.onSurface
                grid.flatMapIndexed { row, cells ->
                    cells.mapIndexedNotNull { col, c ->
                        val got = cellPixel(shot, icon, grid.size, col to row)
                        val said = "tab $i ${if (on) "filled" else "outline"} cell ($col, $row) '$c': ${hex(got)}"
                        said.takeUnless { close(got, if (c == '#') ink else style.surface) }
                    }
                }
            }
        }
    }

    private fun hex(colour: Int) = Integer.toHexString(colour)

    @Test
    fun theFilledGlyphsAreThePixelSetCellForCell() {
        val activity = rig.show()
        val missed = (0 until 4).flatMap { misses(activity, it, listOf(it)) }
        assertEquals(emptyList<String>(), missed)
    }

    @Test
    fun theOutlineGlyphsAreThePixelSetCellForCell() {
        val activity = rig.show()
        val missed = misses(activity, 1, listOf(0, 2, 3)) + misses(activity, 0, listOf(1))
        assertEquals(emptyList<String>(), missed)
    }

    /** A cell of tab [i] that is inked in the filled form and empty in the outline form. */
    private fun solidCell(i: Int): Pair<Int, Int> {
        val filled = TabGlyphCells.FILLED[i]
        val row = filled.indices.first { r -> filled[r].indices.any { solid(i, it, r) } }
        return filled[row].indices.first { solid(i, it, row) } to row
    }

    private fun solid(
        i: Int,
        col: Int,
        row: Int,
    ) = TabGlyphCells.FILLED[i][row][col] == '#' && TabGlyphCells.OUTLINE[i][row][col] == '.'

    @Test
    fun theSelectedGlyphIsFilledInAccentAndTheOthersAreOutlines() {
        val activity = rig.show()
        rig.tapTab(activity, ASSISTANT)
        val style = KitStyle(activity)
        val shot = rig.pages.screenshot()
        rig.onMain {
            rig.bar(activity).cells.forEachIndexed { i, cell ->
                val (col, row) = solidCell(i)
                val ink = cellPixel(shot, cell.getChildAt(0), TabGlyphCells.FILLED[i].size, col to row)
                val want = if (i == ASSISTANT) style.accent else style.surface
                assertTrue("tab $i cell ($col, $row): ${hex(ink)}", close(ink, want))
            }
        }
    }

    @Test
    fun theCellsFollowARightToLeftLayout() {
        val activity = rig.show()
        rig.onMain { activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        rig.settle()
        val lefts = rig.onMain { rig.bar(activity).cells.map { it.boundsDp().left } }
        assertEquals("RTL: Home is not the right-most cell", lefts.sortedDescending(), lefts)
    }

    @Test
    fun theBarShowsOnTopLevelPagesOnly() {
        val activity = rig.show()
        rig.tapTab(activity, SETTINGS)
        rig.open(activity, PageId.LINK)
        assertEquals(View.GONE, rig.onMain { rig.bar(activity).visibility })
        assertTrue("the sub-page has no back button", rig.onMain { rig.page(activity).appBar.backButton != null })
        rig.pressBack()
        assertEquals(View.VISIBLE, rig.onMain { rig.bar(activity).visibility })
    }

    private companion object {
        const val ASSISTANT = 1
        const val SETTINGS = 3
        const val BAND_DP = 64f
        const val TARGET_DP = 48f
        const val ICON_DP = 24f
        const val ICON_TOP_DP = 20f
        const val COLOUR_SLACK = 40

        /** Half a pixel: a probe lands on the centre pixel of a cell, not on its edge. */
        const val HALF_PX = 0.5f
    }
}
