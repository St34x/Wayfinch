// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.res.Configuration
import android.graphics.PointF
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.shell.kit.HomeTile
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.QuickRowState
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import app.hudcompanion.ui.homeNotices
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * T1.413b DoD-UI on the emulator, the Home quick row (PS-21 #4b, UX-APP-116/123/124/125): the three controls are never
 * hidden, the enabled set follows the reason priority and NO reason line is shown (T1.263b r2); a disabled control
 * takes a tap and sends nothing (0 frames on the recording sink); Silent mode shows Off / On and toggles; TalkBack
 * order and full names (also in the one-column mode);
 * RTL swaps the columns and the fill; one screenshot per theme and viewport (`T1380SHOT t1413b-home-...` lines in
 * logcat) with the T1.380 rules.
 */
class QuickRowInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /** The recording sink: every call the row would send out (levels to the glasses, Silent mode, the Position tap). */
    private class Sink(
        val paused: Boolean = false,
    ) {
        val levels = mutableListOf<Int>()
        val silent = mutableListOf<Boolean>()
        var positionTaps = 0

        val total: Int get() = levels.size + silent.size + positionTaps
    }

    private fun open(
        glasses: GlassesState,
        gateOpen: Boolean,
        sink: Sink = Sink(),
        viewport: Viewport = Viewport.REFERENCE,
    ): ShellActivity {
        val activity = rig.show(viewport)
        rig.onMain {
            val home = checkNotNull(activity.home)
            home.render(HomeFacts(LinkRowState.UP, null, glasses, BatteryPill.Level(87, low = false, charging = false)))
            home.quickRow.apply {
                onLevel = { sink.levels += it }
                onSilent = { sink.silent += it }
                onPosition = { sink.positionTaps++ }
                render(QuickRowState(level = LEVEL, auto = false, paused = sink.paused, gateOpen = gateOpen), glasses)
            }
        }
        rig.settle()
        return activity
    }

    private fun row(activity: ShellActivity) = rig.onMain { checkNotNull(activity.home).quickRow }

    private fun tapMiddle(view: View) = rig.pages.tap(view, rig.onMain { view.width } / DENSITY / 2f)

    private fun textsOf(view: View): List<String> =
        rig.onMain {
            val found = mutableListOf<String>()

            fun walk(v: View) {
                if (v is TextView) found += v.text.toString()
                if (v is ViewGroup) (0 until v.childCount).forEach { walk(v.getChildAt(it)) }
            }
            walk(view)
            found
        }

    private fun text(id: Int): String = rig.target.getString(id)

    @Test
    fun theThreeControlsAreNeverHiddenTheReasonOnlyDisablesAndNoReasonLineShows() {
        val cases =
            listOf(
                Case(GlassesState.G5_CONNECTED, false, GATE),
                Case(GlassesState.G5C_IN_CASE, false, NONE),
                Case(GlassesState.G6_AWAY, false, NONE),
                Case(GlassesState.G5_CONNECTED, true, ALL),
            )
        val wrong =
            cases.flatMap { case ->
                val activity = open(case.glasses, case.gateOpen)
                val row = row(activity)
                val (brightness, silent, position) = case.enabled
                val shown = rig.onMain { listOf(row.slider, row.silent, row.position).map { it.visibility } }
                val on = rig.onMain { listOf(row.slider, row.silent, row.position).map { it.isEnabled } }
                val notices = rig.onMain { homeNotices(checkNotNull(activity.home)) }
                listOfNotNull(
                    "${case.name}: hidden $shown".takeIf { shown.any { it != View.VISIBLE } },
                    "${case.name}: enabled $on".takeIf { on != listOf(brightness, silent, position) },
                    "${case.name}: notice lines $notices".takeIf { notices.isNotEmpty() },
                )
            }
        assertEquals(wrong.toString(), emptyList<String>(), wrong)
    }

    @Test
    fun aDisabledControlIsDrawnAt38PercentAndANormalOneAtFull() {
        val closed = row(open(GlassesState.G5_CONNECTED, gateOpen = false))
        assertEquals(0.38f, rig.onMain { closed.slider.alpha }, ALPHA_SLACK)
        assertEquals(0.38f, rig.onMain { closed.position.iconAlpha() }, ALPHA_SLACK)
        assertEquals(1f, rig.onMain { closed.silent.iconAlpha() }, ALPHA_SLACK)
        val open = row(open(GlassesState.G5_CONNECTED, gateOpen = true))
        assertEquals(1f, rig.onMain { open.slider.alpha }, ALPHA_SLACK)
    }

    @Test
    fun aTapOnADisabledControlSendsNothingAndSilentModeStillWorks() {
        val sink = Sink()
        val row = row(open(GlassesState.G5_CONNECTED, gateOpen = false, sink = sink))
        tapMiddle(row.slider)
        tapMiddle(row.position)
        rig.settle()
        assertEquals("a disabled tap reached the sink: $sink", 0, sink.total)
        tapMiddle(row.silent)
        rig.settle()
        assertEquals(listOf(true), sink.silent)
        assertEquals(listOf("On"), textsOf(row.silent).filter { it == "On" || it == "Off" })
        assertEquals(0, sink.levels.size + sink.positionTaps)
    }

    @Test
    fun aTapOnTheBrightnessTileSendsNothing() {
        val sink = Sink()
        val row = row(open(GlassesState.G5_CONNECTED, gateOpen = true, sink = sink))
        tapMiddle(row.slider)
        rig.settle()
        assertEquals("a tap on the tile reached the sink: $sink", 0, sink.total)
        assertEquals("a tap never changes the level", emptyList<Int>(), sink.levels)
        assertEquals(LEVEL, rig.onMain { row.slider.level })
    }

    @Test
    fun silentModeReadsOffThenOn() {
        val off = row(open(GlassesState.G5_CONNECTED, gateOpen = false))
        assertTrue(textsOf(off.silent).toString(), textsOf(off.silent).contains(text(R.string.app_quick_state_off)))
        val on = row(open(GlassesState.G5_CONNECTED, gateOpen = false, sink = Sink(paused = true)))
        assertTrue(textsOf(on.silent).toString(), textsOf(on.silent).contains(text(R.string.app_quick_state_on)))
        assertEquals(text(R.string.app_quick_position_short), textsOf(on.position).single())
    }

    private fun readNode(view: View): AccessibilityNodeInfo = rig.onMain { view.createAccessibilityNodeInfo() }

    /** The alpha of a small tile's icon (the template's icon slot). */
    private fun View.iconAlpha(): Float = checkNotNull((this as HomeTile).iconView).alpha

    private fun talkBack(viewport: Viewport): List<String> {
        val row = row(open(GlassesState.G5_CONNECTED, gateOpen = true, viewport = viewport))
        val order = rig.onMain { ArrayList<View>().also { row.addChildrenForAccessibility(it) } }
        val ours = listOf(row.slider, row.silent, row.position)
        val brightness = readNode(row.slider)
        val silent = readNode(row.silent)
        val position = readNode(row.position)
        val range = brightness.rangeInfo
        val ids = listOf(R.string.app_quick_brightness, R.string.app_quick_silent, R.string.app_quick_position)
        val names = ids.map(::text)
        val clicks = position.actionList.filter { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        val opens = clicks.map { it.label?.toString() }
        val sliderClicks = brightness.actionList.filter { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        val state = rig.target.getString(R.string.app_quick_brightness_state, LEVEL)
        return listOfNotNull(
            "order $order".takeIf { order.filter { it in ours } != ours },
            "slider ${brightness.contentDescription}".takeIf { brightness.contentDescription != names[0] },
            "range ${range?.min}..${range?.max}".takeIf { range?.min != 1f || range.max != 100f },
            "state ${brightness.stateDescription}".takeIf { brightness.stateDescription != state },
            "slider offers a click action $sliderClicks".takeIf { sliderClicks.isNotEmpty() },
            "silent ${silent.contentDescription}".takeIf { silent.contentDescription != names[1] },
            "silent is no switch: ${silent.className}".takeIf { !silent.isCheckable },
            "position ${position.contentDescription}".takeIf { position.contentDescription != names[2] },
            "click label $opens".takeIf { opens != listOf(text(R.string.app_quick_action_open)) },
        )
    }

    @Test
    fun talkBackReadsBrightnessSilentPositionWithTheirFullNamesInOneRow() {
        val wrong = talkBack(Viewport.REFERENCE)
        assertEquals(wrong.toString(), emptyList<String>(), wrong)
    }

    @Test
    fun talkBackReadsTheSameInTheOneColumnAtFont200() {
        val wrong = talkBack(Viewport.SMALL_200)
        assertEquals(wrong.toString(), emptyList<String>(), wrong)
        val activity = open(GlassesState.G5_CONNECTED, gateOpen = true, viewport = Viewport.SMALL_200)
        val home = rig.onMain { checkNotNull(activity.home) }
        assertTrue("font 200 % is one column", rig.onMain { home.oneColumn })
        val row = home.quickRow
        val (slider, silent) = rig.onMain { row.slider.width to row.silent.width }
        assertTrue("slider and Silent mode are full width: $slider / $silent", abs(slider - silent) <= 1 && slider > 0)
    }

    private fun boundsDp(view: View): FloatArray =
        rig.onMain {
            val at = IntArray(2).also { view.getLocationInWindow(it) }
            floatArrayOf(at[0] / DENSITY, (at[0] + view.width) / DENSITY)
        }

    @Test
    fun rightToLeftPutsBrightnessOnTheRightAndGrowsTheFillFromTheRight() {
        val activity = open(GlassesState.G5_CONNECTED, gateOpen = true)
        val row = row(activity)
        rig.onMain { row.slider.level = 1 }
        rig.settle()
        val ltrShot = rig.pages.screenshot()
        val ltr = rig.pages.pixel(ltrShot, row.slider, EDGE_DP, 20f) to rig.pages.pixel(ltrShot, row.slider, 170f, 20f)
        assertEquals("slider starts at 16", 16f, boundsDp(row.slider)[0], 1f)
        rig.onMain { activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL }
        rig.settle()
        assertEquals("slider ends at 396", 396f, boundsDp(row.slider)[1], 1f)
        assertTrue("Silent mode is right of Screen position", boundsDp(row.silent)[0] > boundsDp(row.position)[0])
        val rtlShot = rig.pages.screenshot()
        val rtl = rig.pages.pixel(rtlShot, row.slider, EDGE_DP, 20f) to rig.pages.pixel(rtlShot, row.slider, 170f, 20f)
        assertNotEquals("fill and track look the same", ltr.first, ltr.second)
        assertEquals("the fill grows from the right: the ends swap", ltr.first to ltr.second, rtl.second to rtl.first)
    }

    /** One square tile's parts in dp from the tile's own top-left corner; [textMid] is the middle of the label. */
    private class TileSpot(
        val size: PointF,
        val icon: RectF,
        val line: RectF,
        val textMid: Float,
    )

    /** [view]'s box in dp from the corner [own] (window pixels) of the tile that holds it. */
    private fun boxIn(
        view: View,
        own: IntArray,
        density: Float,
    ): RectF {
        val at = IntArray(2).also { view.getLocationInWindow(it) }
        val (x, y) = (at[0] - own[0]) / density to (at[1] - own[1]) / density
        return RectF(x, y, x + view.width / density, y + view.height / density)
    }

    private fun spotOf(tile: View): TileSpot =
        rig.onMain {
            val home = tile as HomeTile
            val d = tile.resources.displayMetrics.density
            val own = IntArray(2).also { tile.getLocationInWindow(it) }
            val line = boxIn(home.lineView, own, d)
            val drawn = checkNotNull(home.lineView.layout)
            val inLine = (home.lineView.compoundPaddingLeft + (drawn.getLineLeft(0) + drawn.getLineRight(0)) / 2) / d
            val icon = boxIn(checkNotNull(home.iconView), own, d)
            TileSpot(PointF(tile.width / d, tile.height / d), icon, line, line.left + inLine)
        }

    private fun apart(
        one: Float,
        two: Float,
    ): Boolean = abs(one - two) > SLACK_DP

    private fun centreProblems(
        name: String,
        spot: TileSpot,
    ): List<String> {
        val middle = spot.size.x / 2f
        val below = spot.size.y - spot.line.bottom
        return listOfNotNull(
            "$name icon centre ${spot.icon.centerX()} dp, tile centre $middle"
                .takeIf { apart(spot.icon.centerX(), middle) },
            "$name label centre ${spot.textMid} dp, tile centre $middle".takeIf { apart(spot.textMid, middle) },
            "$name label top ${spot.line.top} dp, icon bottom ${spot.icon.bottom} dp"
                .takeIf { apart(spot.line.top - spot.icon.bottom, GAP_DP) },
            "$name group ${spot.icon.top} dp from the top, $below dp from the bottom"
                .takeIf { apart(spot.icon.top, below) },
        )
    }

    private fun sameGeometry(
        one: TileSpot,
        two: TileSpot,
    ): List<String> =
        listOfNotNull(
            "tile sizes ${one.size} / ${two.size}"
                .takeIf { apart(one.size.x, two.size.x) || apart(one.size.y, two.size.y) },
            "icon boxes ${one.icon} / ${two.icon}"
                .takeIf { apart(one.icon.left, two.icon.left) || apart(one.icon.top, two.icon.top) },
            "label lines ${one.line} / ${two.line}"
                .takeIf { apart(one.line.top, two.line.top) || apart(one.line.height(), two.line.height()) },
        )

    @Test
    fun theSilentAndPositionTilesCentreTheirIconAndLabelAndShareOneGeometry() {
        val wrong =
            listOf(Viewport.REFERENCE, Viewport.SMALL).flatMap { viewport ->
                val row = row(open(GlassesState.G5_CONNECTED, gateOpen = true, viewport = viewport))
                val silent = spotOf(row.silent)
                val position = spotOf(row.position)
                centreProblems("${viewport.label} Silent mode", silent) +
                    centreProblems("${viewport.label} Screen position", position) +
                    sameGeometry(silent, position).map { "${viewport.label} $it" }
            }
        assertEquals(wrong.toString(), emptyList<String>(), wrong)
    }

    private fun shots(
        viewport: Viewport,
        dark: Boolean,
    ) {
        display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
        Thread.sleep(NIGHT_MS)
        val activity = open(GlassesState.G5_CONNECTED, gateOpen = false, viewport = viewport)
        val night = rig.onMain { activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK }
        assertEquals("the shell is in the dark theme: $dark", dark, night == Configuration.UI_MODE_NIGHT_YES)
        val report = harness.inspect(activity, "t1413b-home-${if (dark) "dark" else "light"}", viewport, logcat = true)
        val found = rig.homeUnallowed(activity, report, viewport)
        assertEquals(report.summary(), emptyList<Any>(), found)
    }

    @Test
    fun screenshotAt412x915Font100Light() = shots(Viewport.REFERENCE, dark = false)

    @Test
    fun screenshotAt412x915Font100Dark() = shots(Viewport.REFERENCE, dark = true)

    @Test
    fun screenshotAt360x640Font200Light() = shots(Viewport.SMALL_200, dark = false)

    @Test
    fun screenshotAt360x640Font200Dark() = shots(Viewport.SMALL_200, dark = true)

    /** One situation: the glasses state, the gate, what is enabled (Brightness, Silent mode, Position). */
    private class Case(
        val glasses: GlassesState,
        val gateOpen: Boolean,
        val enabled: Triple<Boolean, Boolean, Boolean>,
    ) {
        val name: String get() = "$glasses/gate=$gateOpen"
    }

    private companion object {
        const val LEVEL = 30
        const val ALPHA_SLACK = 0.02f
        const val NIGHT_MS = 2_000L
        const val EDGE_DP = 6f
        private const val SLACK_DP = 1f
        private const val GAP_DP = 4f
        const val DENSITY = 2f
        val NONE = Triple(false, false, false)
        val GATE = Triple(false, true, false)
        val ALL = Triple(true, true, true)
    }
}
