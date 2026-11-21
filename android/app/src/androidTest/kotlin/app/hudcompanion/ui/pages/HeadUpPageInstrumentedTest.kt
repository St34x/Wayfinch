// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.glasses.port.FakeGlasses
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.kit.KitChecks
import app.hudcompanion.kit.KitPages
import app.hudcompanion.kit.KitRig
import app.hudcompanion.kit.all
import app.hudcompanion.kit.boundsDp
import app.hudcompanion.shell.kit.AppBar
import app.hudcompanion.shell.kit.Card
import app.hudcompanion.shell.kit.KitAngleFan
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitSettingRow
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.SectionFooter
import app.hudcompanion.state.GlassesControls
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The HeadUp display page on the emulator (frame F3 of the settings sub-pages design): the page is built by
 * `HeadUpPage.build` over the real `GlassesControls` with a [FakeGlasses] port that records every settings call, shown
 * in the kit gallery at 412 x 915 and tapped and dragged with real pointer events. It checks the places of the design,
 * what is sent for a switch tap, a drag, a TalkBack set-progress and Reset, the refused write, the disabled state
 * before the glasses reported, and shoots the page light and dark (`T1380SHOT headup-...` lines in logcat) for the
 * side-by-side sheet. The last test holds the run so the logcat lines can be read from the build host.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class HeadUpPageInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val pages = KitPages(rig)
    private val harness = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val nightBefore = display.shell("cmd uimode night").trim()
    private val glasses = FakeGlasses()

    init {
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        GlassesControls.port = glasses
        glasses.linkUp()
    }

    @After
    fun restore() {
        GlassesControls.port = null
        GlassesControls.publish(GlassesSettings.UNKNOWN)
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun writes() = glasses.settingsWrites.map { it.kind to it.value }

    private fun report(
        on: Boolean?,
        angle: Int?,
    ) = GlassesControls.publish(GlassesSettings(headUp = on, headUpAngle = angle))

    private fun page(viewport: Viewport = Viewport.REFERENCE): PageFrame =
        pages.show(viewport) { activity, style -> HeadUpPage.build(activity, style, {}) }.second

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun fan(page: PageFrame): KitAngleFan = page.all<KitAngleFan>().single()

    private fun reset(page: PageFrame): KitButton = page.all<KitButton>().single()

    private fun switchRow(page: PageFrame): KitSettingRow<*> = page.all<KitSettingRow<*>>().single()

    private fun shoot(name: String) = assertTrue(harness.shoot("headup-$name", logcat = true).length() > 0)

    private fun night() {
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_SETTLE_MS)
    }

    /** The fan's handle centre on screen in px at [degrees] (design section 4: pivot 52 dp in, R = w - 108). */
    private fun handleAt(
        fan: KitAngleFan,
        degrees: Float,
    ): Pair<Float, Float> {
        val d = fan.resources.displayMetrics.density
        val at = IntArray(2).also { fan.getLocationOnScreen(it) }
        val radius = fan.width / d - HEAD_ROOM_DP
        val pivotY = (radius + VALUE_OFF_DP) * sin(Math.toRadians(MAX_DEGREES)) + TOP_EXTRA_DP
        val rad = Math.toRadians(degrees.toDouble())
        val x = at[0] + (PIVOT_X_DP + radius * cos(rad)) * d
        val y = at[1] + (pivotY - radius * sin(rad)) * d
        return x.toFloat() to y.toFloat()
    }

    private fun drag(
        fan: KitAngleFan,
        from: Float,
        to: Float,
    ) {
        val start = SystemClock.uptimeMillis()
        val (x0, y0) = handleAt(fan, from)
        instrumentation.sendPointerSync(MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, x0, y0, 0))
        var time = start
        for (i in 1..DRAG_STEPS) {
            time += STEP_MS
            val (x, y) = handleAt(fan, from + (to - from) * i / DRAG_STEPS)
            instrumentation.sendPointerSync(MotionEvent.obtain(start, time, MotionEvent.ACTION_MOVE, x, y, 0))
            Thread.sleep(STEP_MS)
        }
        val (x1, y1) = handleAt(fan, to)
        instrumentation.sendPointerSync(MotionEvent.obtain(start, time + STEP_MS, MotionEvent.ACTION_UP, x1, y1, 0))
        Thread.sleep(SETTLE_MS)
    }

    private fun setProgress(
        view: View,
        degrees: Float,
    ) {
        val args = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, degrees) }
        onMain { view.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args) }
        Thread.sleep(SETTLE_MS)
    }

    @Test
    fun aThePageShowsTheSwitchCardTheFanCardWithResetAndTheHintWhereTheDesignSays() {
        report(on = true, angle = 30)
        val page = page()
        val bar = page.all<AppBar>().single().boundsDp()
        val cards = page.all<Card>()
        assertEquals(2, cards.size)
        val (switchCard, fanCard) = cards.map { it.boundsDp() }
        KitChecks.near("switch card below the bar", switchCard.top - bar.bottom, 16f)
        KitChecks.near("switch row", switchRow(page).boundsDp().height(), 72f)
        assertEquals(target.getString(R.string.app_headup_switch), switchRow(page).titleView.text.toString())
        KitChecks.near("fan card below the switch card", fanCard.top - switchCard.bottom, 16f)
        val fan = fan(page).boundsDp()
        val button = reset(page).boundsDp()
        KitChecks.near("fan below the card top", fan.top - fanCard.top, 16f)
        KitChecks.near("Reset below the fan", button.top - fan.bottom, 16f)
        KitChecks.near("card bottom below Reset", fanCard.bottom - button.bottom, 16f)
        KitChecks.near("Reset centred", button.centerX(), fanCard.centerX())
        assertTrue("Reset is ${button.height()} dp high", button.height() >= 48f - 0.6f)
        assertEquals(target.getString(R.string.app_headup_reset), reset(page).text.toString())
        val footer = page.all<SectionFooter>().single()
        KitChecks.near("hint below the fan card", footer.boundsDp().top - fanCard.bottom, 8f)
        assertEquals(target.getString(R.string.app_headup_hint), footer.text.toString())
        val texts = page.all<TextView>().map { it.text.toString() }
        assertFalse("a Recalibrate row is built: $texts", texts.any { it.contains("Recalibrate") })
        assertEquals(30, fan(page).angle)
        assertEquals(View.VISIBLE, fan(page).visibility)
        val report = harness.inspect(page.context as Activity, "headup", Viewport.REFERENCE)
        val broken = KitChecks.unallowed(report, Viewport.REFERENCE)
        assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
        shoot("light")
    }

    @Test
    fun bTheDarkPageIsShotForTheSheet() {
        night()
        report(on = true, angle = 30)
        val page = page()
        assertEquals(30, fan(page).angle)
        assertTrue(fan(page).isEnabled)
        shoot("dark")
    }

    @Test
    fun cNothingIsUsableOrSentBeforeTheGlassesReported() {
        val page = page()
        assertFalse(switchRow(page).isEnabled)
        assertFalse(fan(page).isEnabled)
        assertEquals(View.INVISIBLE, fan(page).visibility) // no value before the first read reply
        assertFalse(reset(page).isEnabled)
        pages.tap(switchRow(page), 100f)
        pages.tap(reset(page), 20f)
        Thread.sleep(SETTLE_MS)
        assertEquals(emptyList<Pair<String, List<Int>>>(), writes())
        shoot("unread-light")
    }

    @Test
    fun dSwitchingOffSendsTheSwitchFrameAloneAndGreysTheFanAtTheSameAngle() {
        report(on = true, angle = 30)
        val page = page()
        pages.tap(switchRow(page), 100f)
        Thread.sleep(SETTLE_MS)
        assertEquals(listOf("setHeadUp" to listOf(0)), writes())
        assertFalse(switchRow(page).checked)
        assertFalse(fan(page).isEnabled)
        assertFalse(reset(page).isEnabled)
        assertEquals(30, fan(page).angle)
        shoot("off-light")
    }

    @Test
    fun eSwitchingOnSendsTheSwitchFrameAlone() {
        report(on = false, angle = 30)
        val page = page()
        assertFalse(fan(page).isEnabled)
        pages.tap(switchRow(page), 100f)
        Thread.sleep(SETTLE_MS)
        assertEquals(listOf("setHeadUp" to listOf(1)), writes())
        assertTrue(switchRow(page).checked)
        assertTrue(fan(page).isEnabled)
        assertTrue(reset(page).isEnabled)
    }

    @Test
    fun fADragOfTheHandleSendsWholeDegreesAndTheFanShowsTheLastOne() {
        report(on = true, angle = 30)
        val page = page()
        drag(fan(page), 30f, 45f)
        val sent = writes()
        assertTrue("nothing sent: $sent", sent.isNotEmpty())
        assertTrue("not only angle writes: $sent", sent.all { it.first == "setHeadUpAngle" && it.second.size == 1 })
        val last = sent.last().second.single()
        assertTrue("the drag ended at $last", last in DRAG_END_RANGE)
        assertEquals(last, fan(page).angle)
    }

    @Test
    fun gATalkBackSetProgressSendsThatAngle() {
        report(on = true, angle = 30)
        val page = page()
        setProgress(fan(page), 50f)
        assertEquals(listOf("setHeadUpAngle" to listOf(50)), writes())
        assertEquals(50, fan(page).angle)
    }

    @Test
    fun hARefusedAngleWritePutsTheHandleBack() {
        report(on = true, angle = 30)
        val page = page()
        glasses.linkDown()
        setProgress(fan(page), 50f)
        assertEquals(listOf("setHeadUpAngle" to listOf(50)), writes())
        assertEquals(30, fan(page).angle)
    }

    @Test
    fun iResetToDefaultSendsThirtyDegrees() {
        report(on = true, angle = 45)
        val page = page()
        assertEquals(45, fan(page).angle)
        pages.tap(reset(page), reset(page).boundsDp().width() / 2f)
        Thread.sleep(SETTLE_MS)
        assertEquals(listOf("setHeadUpAngle" to listOf(30)), writes())
        assertEquals(30, fan(page).angle)
    }

    @Test
    fun jAGlassesReportMovesTheSwitchAndTheFan() {
        report(on = true, angle = 30)
        val page = page()
        pages.change { report(on = true, angle = 20) }
        assertEquals(20, fan(page).angle)
        pages.change { report(on = false, angle = 20) }
        assertFalse(switchRow(page).checked)
        assertFalse(fan(page).isEnabled)
        assertEquals((0.38f * 100).roundToInt(), (fan(page).alpha * 100).roundToInt())
    }

    @Test
    fun zHoldTheRunSoTheScreenshotLinesCanBeRead() {
        Thread.sleep(HOLD_MS)
    }

    private companion object {
        private const val NIGHT_SETTLE_MS = 1_500L
        private const val SETTLE_MS = 600L
        private const val STEP_MS = 30L
        private const val DRAG_STEPS = 15
        private const val HOLD_MS = 45_000L
        private const val HEAD_ROOM_DP = 108f // head 48 + gap 4 + value room 56 (design section 4, radius R = w - 108)
        private const val PIVOT_X_DP = 52f
        private const val VALUE_OFF_DP = 36f
        private const val TOP_EXTRA_DP = 16f // half the 28 dp title line plus 2
        private const val MAX_DEGREES = 60.0
        private val DRAG_END_RANGE = 40..50
    }
}
