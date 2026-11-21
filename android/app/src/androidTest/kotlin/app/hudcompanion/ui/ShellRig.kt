// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.R
import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.GeometryRules
import app.hudcompanion.conformance.Report
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.kit.KitChecks
import app.hudcompanion.kit.KitPages
import app.hudcompanion.kit.KitRig
import app.hudcompanion.kit.NotificationsOn
import app.hudcompanion.kit.all
import app.hudcompanion.shell.kit.BottomBar
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.PageFrame
import org.junit.Assert.assertEquals
import kotlin.math.abs

/**
 * Opens the shell (T1.382b) for the device tests through the kit tests' [KitRig] (a fresh activity per [show], the
 * viewport set before it opens, screenshots allowed) and drives it the way the user does: real taps on the bar cells
 * ([KitPages.tap]) and the system Back key (`input keyevent`). The test reads the bar and the page in front from the
 * view tree only.
 */
class ShellRig(
    val display: DisplayRig,
) {
    val kit = KitRig(display, ShellActivity::class.java.name, NotificationsOn()) // Home must not depend on the device
    val pages = KitPages(kit)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val target = instrumentation.targetContext

    /** The tab names in bar order, from the string resources. */
    val names: List<String> =
        listOf(R.string.app_tab_home, R.string.app_tab_assistant, R.string.app_tab_plugins, R.string.app_tab_settings)
            .map { target.getString(it) }

    fun show(viewport: Viewport = Viewport.REFERENCE): ShellActivity = kit.show(viewport) as ShellActivity

    fun bar(activity: Activity): BottomBar = content(activity).all<BottomBar>().single()

    /** The page in front: the one page frame in the window. */
    fun page(activity: Activity): PageFrame = content(activity).all<PageFrame>().single()

    fun title(activity: Activity): String =
        onMain {
            page(activity)
                .appBar.titleView.text
                .toString()
        }

    /** A real tap in the middle of the cell of tab [index]. */
    fun tapTab(
        activity: Activity,
        index: Int,
    ) {
        val cell = bar(activity).cells[index]
        pages.tap(cell, cell.width / cell.resources.displayMetrics.density / 2f)
        settle()
    }

    /** Opens the sub-page [page] the way a Settings row or a Home card of a later row does. */
    internal fun open(
        activity: ShellActivity,
        page: PageId,
    ) {
        instrumentation.runOnMainSync { activity.open(page) }
        settle()
    }

    /** The system Back key, as the user presses it. */
    fun pressBack() {
        display.shell("input keyevent KEYCODE_BACK")
        settle()
    }

    /** The lifecycle stage of [activity] (resumed, stopped, destroyed, ...). */
    fun stage(activity: Activity): Stage =
        onMain { ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity) }

    fun <T> onMain(read: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(read) }
        return checkNotNull(value).getOrThrow()
    }

    fun settle() {
        instrumentation.waitForIdleSync()
        Thread.sleep(SETTLE_MS)
    }

    private fun content(activity: Activity): View = activity.findViewById(android.R.id.content)

    /**
     * The findings of [report] the shell does not allow. The four bar cells are the one exception, by spec (PS-20:
     * equal cells across the whole width, the whole cell the target): they touch each other and the window edges, so
     * the page is measured without them and the cells are held to the target size, the screen and their gaps from the
     * page's own targets.
     */
    fun unallowed(
        report: Report,
        viewport: Viewport,
    ): List<Finding> {
        val names = names.map { "LinearLayout[$it]" }
        val cells = report.boxes.filter { it.name in names }
        assertEquals("the bar cells were not found: ${report.summary()}", names.size, cells.size)
        val w = viewport.widthDp.toFloat()
        val h = viewport.heightDp.toFloat()
        val page = GeometryRules.check(report.boxes - cells.toSet(), w, h)
        val shape = setOf(ConformanceRule.NEIGHBOUR_GAP, ConformanceRule.MARGIN)
        val own = GeometryRules.check(cells, w, h).filter { it.rule !in shape }
        val mixed =
            report.findings.filter { f ->
                f.rule == ConformanceRule.NEIGHBOUR_GAP && f.subject.split(" / ").count { it in names } == 1
            }
        return page + own + mixed
    }

    /**
     * [unallowed], less the one finding the kit is built to give: list rows flush inside one card
     * ([KitChecks.flushRowsOfOneCard], held to the view tree of [activity]), e.g. the rows of a Settings section.
     */
    fun unallowed(
        activity: Activity,
        report: Report,
        viewport: Viewport,
    ): List<Finding> {
        val cells = names.map { "LinearLayout[$it]" }.toSet()
        val frame = onMain { content(activity).all<PageFrame>().singleOrNull() }
        val scrolls = frame != null && onMain { frame.scroll.canScrollVertically(1) }
        val found = dropClippedAtTheBar(unallowed(report, viewport), cells, scrolls)
        val root = content(activity)
        return onMain { found.filterNot { KitChecks.flushRowsOfOneCard(it.asListRows(), root) } }
    }

    /**
     * The subject with the kit's switch/value row named as the list row it extends (`KitSettingRow` is a `ListRow`;
     * `KitChecks.ROW_NAME` matches the exact name `ListRow` only, and a Settings card mixes both: SET-1, Glasses ->
     * Display -> Notifications). Used for the flush check only; the finding itself is returned unchanged.
     */
    private fun Finding.asListRows(): Finding = copy(subject = subject.replace("KitSettingRow", "ListRow"))

    /**
     * The findings of the Home page that the shell does not allow: [unallowed] of [activity], less the end margin of
     * the half-row glasses tile ([halfRowAllowed]) outside one-column mode, and less the gaps between the bar and a
     * box that the scrolling page clips at the bar (T1.413b: with the quick row Home is taller than a 360 x 640
     * window at font 200 %; a scrolled-off box touches the bar by the nature of a scroll view). The bar cells span the
     * whole width by spec and are measured apart there, so the tile is held to the page's boxes. The margins are
     * measured with Home's kit cards as boxes ([cardBoxes]): a card row ends 16 dp inside its card (PS §2 padding), so
     * the card is the element at the page margin (T1.264b `To-do list` row; a card over the margin still fails).
     */
    fun homeUnallowed(
        activity: ShellActivity,
        report: Report,
        viewport: Viewport,
    ): List<Finding> {
        val cells = names.map { "LinearLayout[$it]" }.toSet()
        val boxes = report.boxes.filterNot { it.name in cells } + cardBoxes(activity)
        val w = viewport.widthDp.toFloat()
        val h = viewport.heightDp.toFloat()
        val margins = GeometryRules.check(boxes, w, h).filter { it.rule == ConformanceRule.MARGIN }
        val found = unallowed(activity, report, viewport).filterNot { it.rule == ConformanceRule.MARGIN } + margins
        if (checkNotNull(activity.home).oneColumn) return found
        return halfRowAllowed(found, boxes, tileBox(activity), w)
    }

    /** The shown kit [Card]s of Home in dp from the window's top-left corner, measured as [tileBox] measures. */
    private fun cardBoxes(activity: ShellActivity): List<Box> =
        onMain {
            val origin = IntArray(2).also { activity.window.decorView.getLocationOnScreen(it) }
            val density = activity.resources.displayMetrics.density
            val cards = checkNotNull(activity.home).frame.all<Card>()
            cards.filter { it.isShown }.map { card ->
                val at = IntArray(2).also { card.getLocationOnScreen(it) }
                val left = (at[0] - origin[0]) / density
                val top = (at[1] - origin[1]) / density
                Box("Card", left, top, left + card.width / density, top + card.height / density, Box.Kind.TEXT)
            }
        }

    /** The Home tile's bounds in dp from the window's top-left corner, measured as ViewTreeBoxes measures a box. */
    fun tileBox(activity: ShellActivity): Box =
        onMain {
            val tile = checkNotNull(activity.home).tile
            val origin = IntArray(2).also { activity.window.decorView.getLocationOnScreen(it) }
            val at = IntArray(2).also { tile.getLocationOnScreen(it) }
            val density = activity.resources.displayMetrics.density
            val left = (at[0] - origin[0]) / density
            val top = (at[1] - origin[1]) / density
            Box("tile", left, top, left + tile.width / density, top + tile.height / density, Box.Kind.TARGET)
        }

    companion object {
        const val SETTLE_MS = 600L
        private const val END = "right edge"

        /**
         * The one rule for every tab: [findings] less the gap findings between one bar cell and one page box
         * ([isClippedAtTheBar]), but only while the page's scroll view can still scroll down ([scrolls]): a box the
         * scroll view cuts at the bar touches it by the nature of a scroll view. A page that cannot scroll keeps them;
         * every other kind of finding stays in both cases.
         */
        fun dropClippedAtTheBar(
            findings: List<Finding>,
            cells: Set<String>,
            scrolls: Boolean,
        ): List<Finding> = if (scrolls) findings.filterNot { isClippedAtTheBar(it, cells) } else findings

        /** A gap finding between one bar cell and one page box: the page scrolls under the bar. */
        fun isClippedAtTheBar(
            finding: Finding,
            cells: Set<String>,
        ): Boolean =
            finding.rule == ConformanceRule.NEIGHBOUR_GAP && finding.subject.split(" / ").count { it in cells } == 1

        fun isEndMargin(finding: Finding): Boolean = finding.rule == ConformanceRule.MARGIN && finding.subject == END

        /**
         * PS-21 7.2 puts the glasses tile in the START half of its row and leaves the end half empty, so the page's
         * rightmost box is not 16 dp from the end (210 dp at 412). That one end-margin finding is dropped only while
         * the tile ends at the half (16 + (content - 8) / 2, content = window - 2 x 16, within 1 dp) and no box lies
         * beyond the tile; a tile past the half, over the margin, or any other box further right keeps it. The start
         * margin and every other rule stay as they are.
         */
        fun halfRowAllowed(
            findings: List<Finding>,
            boxes: List<Box>,
            tile: Box,
            widthDp: Float,
        ): List<Finding> {
            val margin = GeometryRules.marginDp
            val halfEnd = margin + (widthDp - 2 * margin - GeometryRules.minGapDp) / 2
            val tol = GeometryRules.TOLERANCE_DP
            val atHalf = abs(tile.right - halfEnd) <= tol && boxes.all { it.right <= tile.right + tol }
            if (atHalf) return findings.filterNot(::isEndMargin)
            val beyond = boxes.filter { it.right > tile.right + tol }.map { it.name }
            val why = "(half-row rule not met: tile ends at ${tile.right}, half at $halfEnd, further right: $beyond)"
            return findings.map { if (isEndMargin(it)) it.copy(detail = "${it.detail} $why") else it }
        }
    }
}
