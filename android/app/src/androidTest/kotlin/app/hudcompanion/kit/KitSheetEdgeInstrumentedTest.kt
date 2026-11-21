// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.GeometryRules
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.ViewTreeBoxes
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitBannersActivity
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSheetSpec
import app.hudcompanion.uitokens.generated.Reserved
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import app.hudcompanion.uitokens.generated.Color as TokenColor

/**
 * QA T1.379b, edge and failure cases of the kit sheet after the scroll fix (review B-1) that
 * `KitSheetScrollInstrumentedTest` does not reach: light and dark at 360 x 640 and font 200 %, a real swipe on the
 * text, the stack threshold of the actions (font scale 150 %), a sheet with 200 characters of title, an unbroken 120
 * character word and long action labels, a short sheet that must not scroll, a tap on the text that must not close
 * it, a sheet on the safe palette, the target and gap rules over the longest sheet, and screenshots (stdout tag of
 * `ScreenConformance`).
 */
class KitSheetEdgeInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.BANNERS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val nightBefore = display.shell("cmd uimode night").trim()
    private var opened: KitBannersActivity? = null
    private var custom: KitSheet? = null

    @After
    fun tidyUp() {
        instrumentation.runOnMainSync {
            custom?.dismiss()
            opened?.sheet?.dismiss()
        }
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    private fun openSheet(
        viewport: Viewport,
        longBody: Boolean,
        safe: Boolean = false,
        bodyRepeats: Int = 1,
    ): Pair<KitBannersActivity, KitSheet> {
        val activity = rig.show(viewport) as KitBannersActivity
        opened = activity
        instrumentation.runOnMainSync {
            activity.showSheet(longBody = longBody, safe = safe, bodyRepeats = bodyRepeats)
        }
        Thread.sleep(SETTLE_MS)
        return activity to checkNotNull(activity.sheet)
    }

    /** A sheet made by the test (the debug activity has two fixed texts); its actions note "Cancel" / "Forget". */
    private fun openCustom(
        viewport: Viewport,
        spec: Array<String>,
    ): Pair<KitBannersActivity, KitSheet> {
        val activity = rig.show(viewport) as KitBannersActivity
        opened = activity
        instrumentation.runOnMainSync {
            val forget = KitButtonSpec(spec[FORGET], KitButtonStyle.DESTRUCTIVE)
            val cancel = KitButtonSpec(spec[CANCEL], KitButtonStyle.TEXT)
            val content =
                KitSheetSpec(
                    title = spec[TITLE],
                    body = spec[BODY],
                    confirm = KitAction(forget) { activity.taps += "Forget" },
                    dismiss = KitAction(cancel) { activity.taps += "Cancel" },
                )
            val made = KitSheet(activity, activity.style, content)
            custom = made
            made.show()
        }
        Thread.sleep(SETTLE_MS)
        return activity to checkNotNull(custom)
    }

    /** The view's box on the screen in dp. */
    private fun View.screenDp(): RectF {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val d = resources.displayMetrics.density
        return RectF(at[0] / d, at[1] / d, (at[0] + width) / d, (at[1] + height) / d)
    }

    private fun assertOnScreen(
        name: String,
        view: View,
        viewport: Viewport,
    ) {
        val box = view.screenDp()
        assertTrue("$name $box starts outside the ${viewport.label} screen", box.left >= 0f && box.top >= 0f)
        val within = box.right <= viewport.widthDp && box.bottom <= viewport.heightDp
        assertTrue("$name $box ends outside the ${viewport.label} screen", within)
        assertTrue("$name is not shown", view.isShown)
        assertTrue("$name is cut by its parent", view.getGlobalVisibleRect(Rect()))
    }

    private fun tapMiddleOf(view: View) {
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        KitChecks.tapPx(at[0] + view.width / 2f, at[1] + view.height / 2f)
    }

    private fun sendPointer(
        down: Long,
        action: Int,
        x: Float,
        y: Float,
    ) = instrumentation.sendPointerSync(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0))

    private fun swipeUp(
        x: Float,
        fromY: Float,
        toY: Float,
    ) {
        val down = SystemClock.uptimeMillis()
        sendPointer(down, MotionEvent.ACTION_DOWN, x, fromY)
        (1..SWIPE_STEPS).forEach {
            Thread.sleep(SWIPE_STEP_MS)
            sendPointer(down, MotionEvent.ACTION_MOVE, x, fromY + (toY - fromY) * it / SWIPE_STEPS)
        }
        sendPointer(down, MotionEvent.ACTION_UP, x, toY)
        Thread.sleep(SETTLE_MS)
    }

    @Test
    fun theLongestSheetPaintsTheSurfaceOfItsThemeAndReadsAtContrastInLightAndDark() {
        listOf(true, false).forEach { dark ->
            display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
            Thread.sleep(NIGHT_MS)
            val (activity, sheet) = openSheet(Viewport.SMALL_200, longBody = true)
            val night = sheet.frame.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            assertEquals("the app process is in the dark theme: $dark", dark, night == Configuration.UI_MODE_NIGHT_YES)
            val surface = (if (dark) TokenColor.PhoneDark.SURFACE else TokenColor.Phone.SURFACE).toInt() and 0xFFFFFF
            val onFrame = KitChecks.pixel(sheet.frame, PAD_PROBE_DP, sheet.frame.screenDp().height() / 2f) and 0xFFFFFF
            assertEquals("sheet surface, dark=$dark", surface, onFrame)
            sheet.frame.all<TextView>().forEach {
                val ratio = contrast(it.currentTextColor or OPAQUE, surface or OPAQUE)
                assertTrue("dark=$dark text \"${it.text.take(12)}\" contrast $ratio < 4.5", ratio >= TEXT_RATIO)
            }
            assertOnScreen("Forget, dark=$dark", checkNotNull(sheet.confirmButton), Viewport.SMALL_200)
            assertOnScreen("Cancel, dark=$dark", checkNotNull(sheet.dismissButton), Viewport.SMALL_200)
            instrumentation.runOnMainSync { activity.sheet?.dismiss() }
        }
    }

    @Test
    fun aSheetWithASafeConfirmIsDrawnFromTheReservedPaletteInLightAndDark() {
        listOf(true, false).forEach { dark ->
            display.shell("cmd uimode night ${if (dark) "yes" else "no"}")
            Thread.sleep(NIGHT_MS)
            val (activity, sheet) = openSheet(Viewport.REFERENCE, longBody = false, safe = true)
            val safeSurface = (if (dark) Reserved.Safe.SURFACE_DARK else Reserved.Safe.SURFACE_LIGHT).toInt()
            val safeText = (if (dark) Reserved.Safe.ON_SURFACE_DARK else Reserved.Safe.ON_SURFACE_LIGHT).toInt()
            val onFrame = KitChecks.pixel(sheet.frame, PAD_PROBE_DP, sheet.frame.screenDp().height() / 2f)
            assertEquals("safe sheet surface, dark=$dark", safeSurface, onFrame)
            assertEquals("safe title, dark=$dark", safeText, sheet.titleView.currentTextColor)
            listOf(sheet.confirmButton, sheet.dismissButton).forEach { button ->
                assertEquals("safe label, dark=$dark", safeText, checkNotNull(button).currentTextColor)
            }
            ScreenConformance().shoot("ds25-safe-sheet-${if (dark) "dark" else "light"}", logcat = true)
            instrumentation.runOnMainSync { activity.sheet?.dismiss() }
        }
    }

    @Test
    fun aRealSwipeOnTheTextScrollsTitleAndTextWhileTheActionsStayAndStillTap() {
        val (activity, sheet) = openSheet(Viewport.SMALL_200, longBody = true, bodyRepeats = LONG_REPEATS)
        val forgetButton = checkNotNull(sheet.confirmButton)
        val forget = forgetButton.screenDp()
        val cancel = checkNotNull(sheet.dismissButton).screenDp()
        val titleTop = sheet.titleView.screenDp().top
        val at = IntArray(2).also { sheet.scroll.getLocationOnScreen(it) }
        val x = at[0] + sheet.scroll.width / 2f
        swipeUp(x, at[1] + sheet.scroll.height * SWIPE_FROM, at[1] + sheet.scroll.height * SWIPE_TO)
        assertTrue("the swipe scrolled the text (scrollY ${sheet.scroll.scrollY})", sheet.scroll.scrollY > 0)
        assertTrue("the title scrolled up with the text", sheet.titleView.screenDp().top < titleTop - 1f)
        assertEquals("Forget did not move", forget, forgetButton.screenDp())
        assertEquals("Cancel did not move", cancel, checkNotNull(sheet.dismissButton).screenDp())
        assertTrue("the sheet is still showing", sheet.isShowing)
        tapMiddleOf(forgetButton)
        assertEquals(listOf("Forget"), activity.taps)
    }

    @Test
    fun aTapOnTheTextOfTheScrollingSheetDoesNotCloseIt() {
        val (activity, sheet) = openSheet(Viewport.SMALL_200, longBody = true)
        tapMiddleOf(sheet.scroll)
        assertTrue("a tap on the text closed the sheet", sheet.isShowing)
        assertTrue("a tap on the text acted as Cancel: ${activity.taps}", activity.taps.isEmpty())
    }

    @Test
    fun theActionsStackFromFontScale150AndSitSideBySideBelow() {
        val (_, stacked) = openSheet(Viewport(SMALL_W, SMALL_H, fontScale = 1.5f), longBody = false)
        val frame = stacked.frame.screenDp()
        val forget = checkNotNull(stacked.confirmButton).screenDp()
        val cancel = checkNotNull(stacked.dismissButton).screenDp()
        assertTrue("stacked: Forget ${forget.top} is above Cancel ${cancel.top}", forget.top < cancel.top)
        KitChecks.near("stacked gap", cancel.top - forget.bottom, GAP_DP)
        KitChecks.near("stacked Forget left edge", forget.left, frame.left + PAD_DP)
        KitChecks.near("stacked Forget right edge", forget.right, frame.right - PAD_DP)
        KitChecks.near("stacked Cancel right edge", cancel.right, frame.right - PAD_DP)
        val (_, row) = openSheet(Viewport(SMALL_W, SMALL_H, fontScale = 1.4f), longBody = false)
        val rowFrame = row.frame.screenDp()
        val rowForget = checkNotNull(row.confirmButton).screenDp()
        val rowCancel = checkNotNull(row.dismissButton).screenDp()
        KitChecks.near("side by side: same top", rowForget.top, rowCancel.top)
        KitChecks.near("side by side gap", rowForget.left - rowCancel.right, GAP_DP)
        KitChecks.near("side by side: equal widths", rowForget.width(), rowCancel.width())
        KitChecks.near("side by side Cancel left edge", rowCancel.left, rowFrame.left + PAD_DP)
        KitChecks.near("side by side Forget right edge", rowForget.right, rowFrame.right - PAD_DP)
    }

    @Test
    fun aSheetOfTwoHundredCharacterTitleUnbrokenWordAndLongLabelsKeepsItsActionsAt360x640Font200() {
        val texts =
            arrayOf(
                "Forget these glasses? ".repeat(TITLE_REPEATS),
                "W".repeat(UNBROKEN) + " " + "Another long sentence of body text. ".repeat(BODY_REPEATS),
                "Cancel, keep the pair",
                "Forget this pair and delete every key",
            )
        val (activity, sheet) = openCustom(Viewport.SMALL_200, texts)
        val box = sheet.frame.screenDp()
        assertOnScreen("frame", sheet.frame, Viewport.SMALL_200)
        val forgetButton = checkNotNull(sheet.confirmButton)
        val cancelButton = checkNotNull(sheet.dismissButton)
        listOf("Forget" to forgetButton, "Cancel" to cancelButton).forEach { (name, button) ->
            assertOnScreen(name, button, Viewport.SMALL_200)
            val b = button.screenDp()
            val inside = b.left >= box.left + PAD_DP - 0.6f && b.right <= box.right - PAD_DP + 0.6f
            assertTrue("$name $b is wider than the sheet's content", inside)
            assertTrue("$name is under 48 dp high: ${b.height()}", b.height() >= MIN_TARGET_DP - 0.6f)
        }
        val forget = forgetButton.screenDp()
        val cancel = cancelButton.screenDp()
        assertTrue("stacked actions overlap: Forget $forget, Cancel $cancel", forget.bottom <= cancel.top + 0.6f)
        assertTrue("the text scrolls", sheet.scroll.canScrollVertically(1))
        assertTrue("the scroll area ends above Forget", sheet.scroll.screenDp().bottom <= forget.top + 0.6f)
        instrumentation.runOnMainSync { sheet.scroll.fullScroll(View.FOCUS_DOWN) }
        Thread.sleep(SETTLE_MS)
        assertFalse("the end of the text is reached", sheet.scroll.canScrollVertically(1))
        tapMiddleOf(forgetButton)
        tapMiddleOf(cancelButton)
        assertEquals(listOf("Forget", "Cancel"), activity.taps)
    }

    @Test
    fun aShortSheetAtFont200NeedsNoScrollAndIsNotStretched() {
        val (_, sheet) = openSheet(Viewport.SMALL_200, longBody = false)
        assertFalse("the short sheet scrolls", sheet.scroll.canScrollVertically(1))
        assertFalse("the short sheet scrolls up", sheet.scroll.canScrollVertically(-1))
        assertEquals("the scroll area is as tall as its text", sheet.scroll.getChildAt(0).height, sheet.scroll.height)
        assertTrue("the short sheet fills the screen", sheet.frame.screenDp().height() < Viewport.SMALL_200.heightDp)
        assertOnScreen("Forget", checkNotNull(sheet.confirmButton), Viewport.SMALL_200)
    }

    @Test
    fun aOneButtonSheetHasOneFullWidthConfirmAndNoDismissButton() {
        val activity = rig.show(Viewport.REFERENCE) as KitBannersActivity
        opened = activity
        instrumentation.runOnMainSync { activity.showSheet(oneButton = true) }
        Thread.sleep(SETTLE_MS)
        val sheet = checkNotNull(activity.sheet)
        val box = sheet.frame.screenDp()
        val forget = checkNotNull(sheet.confirmButton).screenDp()
        assertNull("a one-button sheet has no dismiss button", sheet.dismissButton)
        KitChecks.near("Forget left edge", forget.left, box.left + PAD_DP)
        KitChecks.near("Forget right edge", forget.right, box.right - PAD_DP)
        KitChecks.near("Forget height", forget.height(), MIN_TARGET_DP)
        ScreenConformance().shoot("ds25-one-button-sheet-${Viewport.REFERENCE.label}", logcat = true)
    }

    @Test
    fun aContentViewScrollsWithTheTextAndTheButtonsStayBelowIt() {
        val activity = rig.show(Viewport.SMALL_200) as KitBannersActivity
        opened = activity
        lateinit var content: TextView
        instrumentation.runOnMainSync {
            content = TextView(activity).apply { text = "A line of the content block. ".repeat(CONTENT_REPEATS) }
            val ok = KitAction(KitButtonSpec("Done", KitButtonStyle.FILLED)) { activity.taps += "Done" }
            val spec = KitSheetSpec("Content", "Text above it.", ok, null, null, content)
            val made = KitSheet(activity, activity.style, spec)
            custom = made
            made.show()
        }
        Thread.sleep(SETTLE_MS)
        val sheet = checkNotNull(custom)
        val done = checkNotNull(sheet.confirmButton)
        val inside = generateSequence<View>(content) { it.parent as? View }.any { it === sheet.scroll }
        assertTrue("the content is inside the scrolling area", inside)
        assertTrue("the content is taller than the room, so the area scrolls", sheet.scroll.canScrollVertically(1))
        assertOnScreen("Done", done, Viewport.SMALL_200)
        val doneBox = done.screenDp()
        assertTrue("the scroll area ends above Done", sheet.scroll.screenDp().bottom <= doneBox.top + 0.6f)
        instrumentation.runOnMainSync { sheet.scroll.fullScroll(View.FOCUS_DOWN) }
        Thread.sleep(SETTLE_MS)
        val contentBottom = content.screenDp().bottom
        assertTrue("the end of the content is visible", contentBottom <= sheet.scroll.screenDp().bottom + 0.6f)
        assertEquals("Done did not move", doneBox, done.screenDp())
        tapMiddleOf(done)
        assertEquals(listOf("Done"), activity.taps)
    }

    @Test
    fun theLongestSheetConformsToTheTargetAndGapRulesAt360x640Font200() {
        val (_, sheet) = openSheet(Viewport.SMALL_200, longBody = true)
        var boxes = emptyList<Box>()
        val decor = checkNotNull(sheet.window).decorView
        instrumentation.runOnMainSync { boxes = ViewTreeBoxes.collect(decor.findViewById(android.R.id.content), decor) }
        val width = Viewport.SMALL_200.widthDp.toFloat()
        val height = Viewport.SMALL_200.heightDp.toFloat()
        val broken = GeometryRules.check(boxes, width, height).filter { it.rule != ConformanceRule.MARGIN }
        assertTrue("sheet rules broken at 360x640 font 200: $broken", broken.isEmpty())
        assertTrue("no targets measured", boxes.any { it.kind == Box.Kind.TARGET })
        assertTrue("the sheet is shown", sheet.frame.isShown)
    }

    @Test
    fun theLongestSheetOnScreenshotsInLightAndDarkAndScrolledToItsEnd() {
        val harness = ScreenConformance()
        val (_, light) = openSheet(Viewport.SMALL_200, longBody = true)
        assertTrue(harness.shoot("kit-sheet-light-${Viewport.SMALL_200.label}", logcat = true).length() > 0)
        instrumentation.runOnMainSync { light.scroll.fullScroll(View.FOCUS_DOWN) }
        Thread.sleep(SETTLE_MS)
        assertTrue(harness.shoot("kit-sheet-light-scrolled-${Viewport.SMALL_200.label}", logcat = true).length() > 0)
        display.shell("cmd uimode night yes")
        Thread.sleep(NIGHT_MS)
        openSheet(Viewport.SMALL_200, longBody = true)
        assertTrue(harness.shoot("kit-sheet-dark-${Viewport.SMALL_200.label}", logcat = true).length() > 0)
    }

    private companion object {
        private const val SETTLE_MS = 700L
        private const val NIGHT_MS = 2_000L
        private const val SWIPE_STEPS = 10
        private const val SWIPE_STEP_MS = 20L
        private const val SWIPE_FROM = 0.8f
        private const val SWIPE_TO = 0.2f
        private const val PAD_DP = 24f
        private const val PAD_PROBE_DP = 12f
        private const val GAP_DP = 8f
        private const val MIN_TARGET_DP = 48f
        private const val TEXT_RATIO = 4.5
        private const val OPAQUE = 0xFF000000.toInt()
        private const val SMALL_W = 360
        private const val SMALL_H = 640
        private const val TITLE_REPEATS = 10
        private const val UNBROKEN = 120
        private const val BODY_REPEATS = 40
        private const val LONG_REPEATS = 3
        private const val CONTENT_REPEATS = 60
        private const val TITLE = 0
        private const val BODY = 1
        private const val CANCEL = 2
        private const val FORGET = 3
    }
}
