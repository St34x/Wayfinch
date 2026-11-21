// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.core.view.ViewCompat
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.kit.all
import app.hudcompanion.kit.allSwitchRows
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.QuickRowInputs
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import app.hudcompanion.ui.pages.HomeFacts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * T1.462 on the emulator, the Home glasses controls through the real Home page and a fake glasses port
 * ([FakeGlasses] as `GlassesControls.port`, as the debug build's idle hook sets the real one): a drag on the
 * Brightness slider sends the manual level, a tap on the tile opens nothing and sends nothing (Auto brightness is a
 * row on the Settings page), the Silent tile sends the firmware's silent frame, the Position tile opens
 * the Screen position page whose Height stop goes out with the distance, a refused write shows the state before it,
 * and without a link all three tiles are disabled; the Brightness tile reads Auto at rest while auto brightness is on,
 * the percent under a dragging finger at every step, and the percent at rest with auto off (Q142). Screenshots
 * (`T1380SHOT t1462-*`, `q142-*` in logcat): dark Home and the Screen position page.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class HomeGlassesControlsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val shots = ScreenConformance()
    private val glasses = FakeGlasses()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @Before
    fun wire() {
        glasses.linkUp()
        GlassesControls.port = glasses
        GlassesControls.publish(GlassesSettings(level = 60, auto = false, height = 4, distance = 2, silent = false))
    }

    @After
    fun unwire() {
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        QuickRowInputs(SettingsStore(PrefsSettingsStorage(rig.target), SettingsLog {})).use { it.setPaused(false) }
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun open(facts: HomeFacts = LINKED): ShellActivity {
        val activity = rig.show()
        rig.onMain { checkNotNull(activity.home).render(facts) }
        rig.settle()
        return activity
    }

    private fun row(activity: ShellActivity) = rig.onMain { home(activity).quickRow }

    /** Home of [activity]; main thread only (inside `rig.onMain`, which must not nest). */
    private fun home(activity: ShellActivity) = checkNotNull(activity.home)

    private fun tapMiddle(view: View) = rig.pages.tap(view, rig.onMain { view.width } / density(view) / 2f)

    private fun density(view: View) = view.resources.displayMetrics.density

    private fun writes() = glasses.settingsWrites.map { it.kind to it.value }

    /** What TalkBack reads for [slider] now (the state text that follows the visible value). */
    private fun spoken(slider: View): String =
        rig.onMain { ViewCompat.getStateDescription(slider)?.toString().orEmpty() }

    /**
     * A real horizontal drag across [view] from [fromDp] to [toDp] (dp from its left edge), in small steps;
     * [onStep] runs after each move with the finger still down (step 1..STEPS).
     */
    private fun drag(
        view: View,
        fromDp: Float,
        toDp: Float,
        onStep: (Int) -> Unit = {},
    ) {
        val d = density(view)
        val at = IntArray(2).also { rig.onMain { view.getLocationOnScreen(it) } }
        val y = at[1] + rig.onMain { view.height } / 2f
        val down = SystemClock.uptimeMillis()
        val startX = at[0] + fromDp * d
        instrumentation.sendPointerSync(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, startX, y, 0))
        for (step in 1..STEPS) {
            val x = at[0] + (fromDp + (toDp - fromDp) * step / STEPS) * d
            val time = down + step * STEP_MS
            instrumentation.sendPointerSync(MotionEvent.obtain(down, time, MotionEvent.ACTION_MOVE, x, y, 0))
            instrumentation.waitForIdleSync()
            onStep(step)
        }
        val end = down + (STEPS + 1) * STEP_MS
        instrumentation.sendPointerSync(MotionEvent.obtain(down, end, MotionEvent.ACTION_UP, at[0] + toDp * d, y, 0))
        rig.settle()
    }

    /** How many views of [root] are on screen now (shown, all the way up); a pop-up adds some. */
    private fun shownViews(root: View): Int {
        val group = root as? ViewGroup
        val inside = group?.let { g -> (0 until g.childCount).sumOf { shownViews(g.getChildAt(it)) } } ?: 0
        return (if (root.isShown) 1 else 0) + inside
    }

    @Test
    fun a1ScreenshotsDarkHomeAndPosition() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        val activity = open()
        shots.shoot("t1462-home-dark", logcat = true)
        tapMiddle(row(activity).position)
        rig.settle()
        shots.shoot("t1462-position-dark", logcat = true)
    }

    @Test
    fun aDragOnTheSliderSendsTheManualLevel() {
        val activity = open()
        drag(row(activity).slider, 30f, 170f)
        val last = writes().last()
        assertEquals("setBrightness", last.first)
        assertTrue("the level grew from 60: $last", last.second.single() > 60)
    }

    @Test
    fun bATapOnTheBrightnessTileOpensNothingAndSendsNothing() {
        val activity = open()
        val before = rig.onMain { shownViews(rig.page(activity)) }
        tapMiddle(row(activity).slider)
        rig.settle()
        assertEquals("a tap on the tile opened a view", before, rig.onMain { shownViews(rig.page(activity)) })
        assertEquals("no switch on Home", 0, rig.onMain { rig.page(activity).allSwitchRows().size })
        assertEquals("no frame for a tap: ${writes()}", emptyList<Any>(), writes())
        assertEquals("the level is the glasses' 60", 60, rig.onMain { home(activity).quickRow.slider.level })
    }

    @Test
    fun dTheSilentTileSendsTheFirmwareSilentFrame() {
        val activity = open()
        tapMiddle(row(activity).silent)
        rig.settle()
        assertEquals("setSilent" to listOf(1), writes().last())
        assertEquals(true, GlassesControls.state.silent)
    }

    @Test
    fun eThePositionTileOpensTheScreenPositionPageAndAHeightStopGoesOut() {
        val activity = open()
        tapMiddle(row(activity).position)
        rig.settle()
        assertEquals(rig.target.getString(R.string.app_position_title), rig.title(activity))
        val bars = rig.onMain { rig.page(activity).all<SeekBar>() }
        assertEquals("Distance and Height", 2, bars.size)
        assertEquals(listOf(2, 4), rig.onMain { bars.map { it.progress } })
        val height = bars[1]
        rig.pages.tap(height, rig.onMain { height.width } / density(height) - 2f)
        rig.settle()
        assertEquals("setPosition" to listOf(12, 2), writes().last())
    }

    @Test
    fun fARefusedLevelShowsTheStateBefore() {
        val activity = open()
        glasses.linkDown() // the port refuses every settings call now; Home still shows the glasses connected
        drag(row(activity).slider, 30f, 170f)
        assertEquals("setBrightness", writes().last().first)
        assertEquals("the slider is back on the glasses' 60", 60, rig.onMain { home(activity).quickRow.slider.level })
    }

    @Test
    fun gWithoutTheGlassesAllThreeTilesAreDisabled() {
        val activity = open(LINKED.copy(glasses = GlassesState.G6_AWAY))
        val tiles = row(activity).let { listOf(it.slider, it.silent, it.position) }
        assertEquals(listOf(false, false, false), rig.onMain { tiles.map { it.isEnabled } })
        tapMiddle(row(activity).silent)
        assertEquals("a disabled tile sends nothing", emptyList<Any>(), writes())
    }

    @Test
    fun hAutoOnAtRestTheTileAndTalkBackReadAuto() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        GlassesControls.publish(GlassesSettings(level = 60, auto = true, height = 4, distance = 2, silent = false))
        val activity = open()
        val slider = row(activity).slider
        assertEquals("the glasses report auto on", true, rig.onMain { slider.auto })
        assertEquals("the fill is on the reported 60", 60, rig.onMain { slider.level })
        shots.shoot("q142-home-auto-rest-dark", logcat = true)
        assertEquals("Auto", spoken(slider))
    }

    @Test
    fun iADragWithAutoOnReadsThePercentUnderTheFingerAtEveryStep() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        GlassesControls.publish(GlassesSettings(level = 60, auto = true, height = 4, distance = 2, silent = false))
        val activity = open()
        val slider = row(activity).slider
        assertEquals("at rest before the drag", "Auto", spoken(slider))
        val seen = mutableListOf<Pair<Int, String>>()
        drag(slider, 30f, 170f) { step ->
            seen += rig.onMain { slider.level } to spoken(slider)
            if (step == STEPS / 2) shots.shoot("q142-home-drag-mid-dark", logcat = true)
        }
        assertTrue(
            "the label is the percent of the level under the finger at every step: $seen",
            seen.all { (level, text) -> text == "$level percent" },
        )
        assertTrue("the level moved up from 60: $seen", seen.last().first > 60)
        assertEquals("a successful drag turns auto off, as on main", false, GlassesControls.state.auto)
        assertEquals("setBrightness", writes().last().first)
        assertEquals("auto off at rest reads the percent", "${seen.last().first} percent", spoken(slider))
    }

    @Test
    fun jADragThatTheGlassesRefuseLeavesAutoOnAndTheTileReadsAutoAgain() {
        GlassesControls.publish(GlassesSettings(level = 60, auto = true, height = 4, distance = 2, silent = false))
        val activity = open()
        glasses.linkDown() // the port refuses the settings write; the reported auto stays on
        val slider = row(activity).slider
        val midDrag = mutableListOf<String>()
        drag(slider, 30f, 170f) { midDrag += spoken(slider) }
        assertTrue("a percent while the finger is down: $midDrag", midDrag.all { it.endsWith(" percent") })
        assertEquals("the finger is up and auto is still on", "Auto", spoken(slider))
    }

    @Test
    fun kAutoOffAtRestTheTileReadsThePercent() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        val activity = open()
        val slider = row(activity).slider
        assertEquals("the glasses report auto off", false, rig.onMain { slider.auto })
        shots.shoot("q142-home-auto-off-dark", logcat = true)
        assertEquals("60 percent", spoken(slider))
    }

    @Test
    fun zHoldTheLogcatFilesForTheScreenshotPoll() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        private const val NIGHT_MS = 2_000L
        private const val STEPS = 12
        private const val STEP_MS = 30L
        private const val HOLD_MS = 45_000L
        val LINKED =
            HomeFacts(
                LinkRowState.UP,
                null,
                GlassesState.G5_CONNECTED,
                BatteryPill.Level(87, low = false, charging = false),
            )
    }
}
