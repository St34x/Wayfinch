// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.Finding
import app.hudcompanion.conformance.GeometryRules
import app.hudcompanion.conformance.Report
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.ListRow
import app.hudcompanion.shell.kit.RowContent
import app.hudcompanion.shell.kit.RowTrailing
import kotlin.math.abs

/**
 * The geometry rules of the kit as functions that throw [AssertionError] with the measured value. The kit tests run
 * them on the real gallery; the planted-negative tests run the same functions on a deliberately wrong view and expect
 * the error, so a rule that could never fail is caught.
 */
object KitChecks {
    private const val TOLERANCE_DP = 0.6f // one pixel at the 2x density of the rig
    private const val FLUSH_DP = 1.5f // the 1 dp divider and a pixel of rounding
    private const val CHANNEL = 0xFF
    private const val CHANNEL_STEP = 2 // a tinted vector rounds a channel by one step at its anti-aliased edge
    private val CHANNEL_SHIFTS = listOf(16, 8, 0)
    private const val BACK_LEFT_DP = 4f // spec: the back button of a sub-page sits at x 4..52
    private val ROW_NAME = Regex("""ListRow(\[.*])?""")
    private val APART = Regex("""^(\d+(\.\d+)?) dp apart""")
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun near(
        what: String,
        actual: Float,
        expected: Float,
    ) {
        if (abs(actual - expected) > TOLERANCE_DP) throw AssertionError("$what: $actual dp, expected $expected dp")
    }

    fun height(
        view: View,
        expectedDp: Int,
    ) = near("${view.javaClass.simpleName} height", view.boundsDp().height(), expectedDp.toFloat())

    fun atLeastHeight(
        view: View,
        minDp: Int,
    ) {
        val h = view.boundsDp().height()
        if (h <
            minDp - TOLERANCE_DP
        ) {
            throw AssertionError("${view.javaClass.simpleName} height $h dp, minimum $minDp dp")
        }
    }

    /** Padding 16 left and right, none above and below (rows are flush) and corner radius 12 (the card's shape). */
    fun cardShape(card: Card) {
        val sides = listOf(card.paddingLeft, card.paddingRight).map { card.dp(it) }
        sides.forEach { near("card side padding", it, 16f) }
        listOf(card.paddingTop, card.paddingBottom).forEach { near("card vertical padding", card.dp(it), 0f) }
        val shape = card.background as? GradientDrawable ?: throw AssertionError("card background is not a shape")
        near("card radius", card.dp(1) * shape.cornerRadius, 12f)
    }

    /** The view's left and right edge are 16 dp from the window edges (it is a screen block). */
    fun sideMargins(
        view: View,
        windowWidthDp: Int,
    ) {
        val b = view.boundsDp()
        near("${view.javaClass.simpleName} left margin", b.left, 16f)
        near("${view.javaClass.simpleName} right margin", windowWidthDp - b.right, 16f)
    }

    fun appBar(
        bar: AppBar,
        windowWidthDp: Int,
    ) {
        height(bar, 64)
        near("app bar width", bar.boundsDp().width(), windowWidthDp.toFloat())
    }

    /** Every clickable, shown view is at least 48 x 48 dp. */
    fun targets(root: View) {
        root.all<View>().filter { it.isClickable && it.isShown }.forEach {
            val b = it.boundsDp()
            if (b.width() < 48f - TOLERANCE_DP || b.height() < 48f - TOLERANCE_DP) {
                throw AssertionError("target ${it.javaClass.simpleName} is ${b.width()} x ${b.height()} dp, minimum 48")
            }
        }
    }

    /**
     * True for the one T1.380 finding the kit is built to give: two list rows of one card, flush with the 1 dp divider
     * between them (PS §2 vertical rhythm: "rows are flush inside one card"; the whole row is the target). Rows that
     * overlap, rows more than [FLUSH_DP] apart, and any target that is not a kit row stay findings.
     */
    fun flushRows(finding: Finding): Boolean {
        val names = finding.subject.split(" / ")
        val rows = names.size == 2 && names.all { ROW_NAME.matches(it) }
        val apart = APART.find(finding.detail)
        val gap = apart?.groupValues?.get(1)?.toFloatOrNull()
        val flush = gap != null && gap <= FLUSH_DP
        return finding.rule == ConformanceRule.NEIGHBOUR_GAP && rows && flush
    }

    /**
     * [flushRows], held to the view tree of [root]: the exception stands only while no two shown rows of DIFFERENT
     * parents (two cards overlapping so that their rows touch) are [FLUSH_DP] or less apart (QA T1.379a finding 7).
     */
    fun flushRowsOfOneCard(
        finding: Finding,
        root: View,
    ): Boolean {
        if (!flushRows(finding)) return false
        val rows = root.all<ListRow>().filter { it.isShown }.map { it to it.boundsDp() }
        return rows.none { (a, boxA) ->
            rows.any { (b, boxB) -> a.parent !== b.parent && abs(boxB.top - boxA.bottom) <= FLUSH_DP }
        }
    }

    /**
     * What [report] shows that the kit does not allow: its findings less the flush rows ([flushRows]) and less the
     * margin finding of the back button. Spec `10-phone-screens.md` section 2 puts the back button of a sub-page at
     * x 4..52 (glyph at 16..40), so it is outside T1.380's 16 dp margin rule; when the page has one, the margin is
     * measured again without that one box, so the rest of the page is still held to 16 dp.
     */
    fun unallowed(
        report: Report,
        viewport: Viewport,
    ): List<Finding> {
        val back = report.boxes.firstOrNull { isBackButton(it) }
        val kept = report.findings.filterNot { flushRows(it) || (back != null && it.rule == ConformanceRule.MARGIN) }
        if (back == null) return kept
        val without = GeometryRules.check(report.boxes - back, viewport.widthDp.toFloat(), viewport.heightDp.toFloat())
        return kept + without.filter { it.rule == ConformanceRule.MARGIN }
    }

    private fun isBackButton(box: Box): Boolean =
        box.name.startsWith("FrameLayout[Back") && abs(box.left - BACK_LEFT_DP) <= 1f && abs(box.width - 48f) <= 1f

    /** The colour on screen at [xDp], [yDp] from the top-left corner of [view] (a screenshot of the whole display). */
    fun pixel(
        view: View,
        xDp: Float,
        yDp: Float,
    ): Int {
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        val d = view.resources.displayMetrics.density
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        return shot.getPixel((at[0] + xDp * d).toInt(), (at[1] + yDp * d).toInt())
    }

    /** Fails with both colours in hex when the pixel at [xDp], [yDp] of [view] is not [expected]. */
    fun pixelIs(
        view: View,
        xDp: Float,
        yDp: Float,
        expected: Int,
    ) {
        val actual = pixel(view, xDp, yDp)
        if (actual != expected) {
            val name = view.javaClass.simpleName
            throw AssertionError("$name pixel ($xDp, $yDp) dp is ${hex(actual)}, expected ${hex(expected)}")
        }
    }

    /** What TalkBack would speak for [view]: its own text or description, its label, else the text below it. */
    fun spokenName(view: View): String {
        val node = view.createAccessibilityNodeInfo()
        val own = listOfNotNull(node.text, node.contentDescription, labelText(view)).map { it.toString() }
        if (own.any { it.isNotBlank() }) return own.first { it.isNotBlank() }
        return view
            .all<TextView>()
            .filter { it.isShown }
            .joinToString(" ") { it.text }
            .trim()
    }

    /**
     * The text of the view in [view]'s window whose `labelFor` is [view] (the platform reports it as the node's
     * `labeledBy`). Read from the views, because `AccessibilityNodeInfo.getLabeledBy` throws "Cannot perform this
     * action on a not sealed instance" on a node made by `createAccessibilityNodeInfo` (api36).
     */
    fun labelText(view: View): CharSequence? {
        if (view.id == View.NO_ID) return null
        return view.rootView
            .all<TextView>()
            .firstOrNull { it.labelFor == view.id }
            ?.text
    }

    /** True when each of [colours] is within [CHANNEL_STEP] of [expected] per RGB channel (tint rounding). */
    fun sameColour(
        colours: Set<Int>,
        expected: Int,
    ): Boolean = colours.isNotEmpty() && colours.all { channelsNear(it, expected) }

    private fun channelsNear(
        a: Int,
        b: Int,
    ): Boolean = CHANNEL_SHIFTS.all { abs((a shr it and CHANNEL) - (b shr it and CHANNEL)) <= CHANNEL_STEP }

    private fun hex(argb: Int): String = "#%08X".format(argb)

    /** A tap at [xDp] from the row's left edge toggles the switch exactly once. */
    fun tapToggles(
        row: ListRow,
        xDp: Float,
    ) {
        val before = row.checked
        tap(row, xDp)
        if (row.checked == before) throw AssertionError("a tap $xDp dp into the switch row did not toggle it")
        tap(row, xDp) // back to where it was
    }

    fun tap(
        view: View,
        xDp: Float,
    ) {
        val d = view.resources.displayMetrics.density
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        tapPx(at[0] + xDp * d, at[1] + view.height / 2f)
    }

    /** A tap [xDp], [yDp] from the top-left corner of the screen (the scrim of a dialog, say). */
    fun tapScreen(
        xDp: Float,
        yDp: Float,
    ) {
        val d = instrumentation.targetContext.resources.displayMetrics.density
        tapPx(xDp * d, yDp * d)
    }

    fun tapPx(
        x: Float,
        y: Float,
    ) {
        val down = SystemClock.uptimeMillis()
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down + 50, MotionEvent.ACTION_UP, x, y, 0))
        Thread.sleep(500)
    }
}

/** Every switch row of the view tree: a [ListRow] with a [RowTrailing.Switch] (the one row kind since DS-12). */
internal fun View.allSwitchRows(): List<ListRow> = all<ListRow>().filter { it.switchView != null }

/** A switch row titled [title], off, with the default On / Off summary. */
internal fun switchRowOf(
    context: Context,
    style: KitStyle,
    title: CharSequence,
): ListRow = ListRow(context, style, RowContent(title, trailing = RowTrailing.Switch()))
