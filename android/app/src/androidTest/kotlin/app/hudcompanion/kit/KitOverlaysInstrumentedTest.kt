// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.graphics.RectF
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.Box
import app.hudcompanion.conformance.ConformanceRule
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.GeometryRules
import app.hudcompanion.conformance.ViewTreeBoxes
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitBannersActivity
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.KitSheet
import app.hudcompanion.shell.kit.KitSnackbar
import app.hudcompanion.shell.kit.KitSnackbarResult
import app.hudcompanion.shell.kit.KitStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.379b round 2, snackbar and bottom sheet on api36: the snackbar sits between the 16 dp margins, is at least 48
 * high, has an action of at least 48 x 48, is a polite live region and stays 6 s; the sheet is a platform window as
 * wide as the screen at its bottom, padded 24, its actions 48 high and 8 apart (or one full-width button), covered
 * touches rejected, nothing focused, secure like the screens, Back and a tap on the dimmed page acting as Cancel. One
 * recipe number per test.
 */
class KitOverlaysInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.BANNERS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val both = listOf(Viewport.REFERENCE, Viewport.SMALL)
    private var opened: KitBannersActivity? = null

    @After
    fun closeSheet() {
        opened?.let { activity -> instrumentation.runOnMainSync { activity.sheet?.dismiss() } }
    }

    private fun each(
        viewports: List<Viewport>,
        check: (KitBannersActivity, Viewport) -> Unit,
    ) = viewports.forEach {
        val activity = rig.show(it) as KitBannersActivity
        opened = activity
        check(activity, it)
    }

    private fun onMain(body: () -> Unit) = instrumentation.runOnMainSync(body)

    private fun KitBannersActivity.snackbars(): List<KitSnackbar> = findViewById<View>(android.R.id.content).all()

    private fun KitBannersActivity.snackbarView(): KitSnackbar =
        findViewById<View>(android.R.id.content).all<KitSnackbar>().single()

    private fun KitBannersActivity.withSnackbar(): KitSnackbar {
        onMain { showSnackbar() }
        Thread.sleep(SETTLE_MS)
        return snackbarView()
    }

    @Test
    fun theSnackbarSitsBetweenTheMarginsAndIsAtLeast48High() =
        each(both) { activity, viewport ->
            val bar = activity.withSnackbar().boundsDp()
            KitChecks.near("left", bar.left, 16f)
            KitChecks.near("right", viewport.widthDp - bar.right, 16f)
            assertTrue("height ${bar.height()}", bar.height() >= 48f - 0.6f)
        }

    @Test
    fun theSnackbarSitsEightDpAboveTheEdgeOfItsHost() =
        each(both) { activity, _ ->
            val bar = activity.withSnackbar()
            val host = bar.parent as View
            KitChecks.near("gap above the host edge", host.boundsDp().bottom - bar.boundsDp().bottom, 8f)
        }

    @Test
    fun theSnackbarActionIsATargetOfAtLeast48By48() =
        each(both) { activity, _ ->
            val box = checkNotNull(activity.withSnackbar().actionView).boundsDp()
            val ok = box.width() >= 48f - 0.6f && box.height() >= 48f - 0.6f
            assertTrue("action ${box.width()} x ${box.height()}", ok)
        }

    @Test
    fun theSnackbarActionEndsItAsActionAndTheBarGoes() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val bar = activity.withSnackbar()
            onMain { checkNotNull(bar.actionView).performClick() }
            Thread.sleep(SETTLE_MS)
            assertEquals(KitSnackbarResult.ACTION, activity.snackbarEnd)
            assertTrue("the bar is gone", activity.snackbars().isEmpty())
        }

    @Test
    fun theSnackbarIsAPoliteLiveRegion() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, activity.withSnackbar().accessibilityLiveRegion)
        }

    @Test
    fun theSnackbarDrawsOnSurfaceWithSurfaceText() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val bar = activity.withSnackbar()
            val style = KitStyle(activity)
            KitChecks.pixelIs(bar, 8f, 24f, style.onSurface)
            assertEquals(style.surface, bar.messageView.currentTextColor)
        }

    @Test
    fun theSnackbarStaysSixSecondsAndThenEndsAsTimedOut() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            activity.withSnackbar()
            Thread.sleep(SIX_S_MINUS_MS)
            assertEquals("still there after 4.9 s", 1, activity.snackbars().size)
            Thread.sleep(SIX_S_PLUS_MS)
            assertTrue("gone after 6.6 s", activity.snackbars().isEmpty())
            assertEquals(KitSnackbarResult.TIMED_OUT, activity.snackbarEnd)
        }

    private fun KitBannersActivity.withSheet(oneButton: Boolean = false): KitSheet {
        onMain { showSheet(oneButton = oneButton) }
        Thread.sleep(SETTLE_MS)
        return checkNotNull(sheet)
    }

    private fun KitSheet.textStartingWith(start: String): TextView =
        frame.all<TextView>().first { it.text.toString().startsWith(start) }

    @Test
    fun aSheetIsAsWideAsTheWindowAndSitsAtItsBottom() =
        each(both) { activity, viewport ->
            val frame = activity.withSheet().frame.screenDp()
            KitChecks.near("width", frame.width(), viewport.widthDp.toFloat())
            KitChecks.near("left", frame.left, 0f)
            val gap = viewport.heightDp - frame.bottom
            val message = "the sheet ends $gap dp above the bottom edge of the ${viewport.label} screen"
            assertTrue(message, gap in 0f..MAX_BAR_DP)
        }

    /** The view's box on the screen in dp (the sheet's own window does not start at the top left corner). */
    private fun View.screenDp(): RectF {
        val at = IntArray(2)
        getLocationOnScreen(at)
        val d = resources.displayMetrics.density
        return RectF(at[0] / d, at[1] / d, (at[0] + width) / d, (at[1] + height) / d)
    }

    @Test
    fun aSheetPadsItsContentBy24() =
        each(both) { activity, _ ->
            val sheet = activity.withSheet()
            val box = sheet.frame.boundsDp()
            KitChecks.near("title x", sheet.titleView.boundsDp().left, box.left + 24f)
            KitChecks.near("title y", sheet.titleView.boundsDp().top, box.top + 24f)
            val sheetBottom = box.bottom
            val actions = listOf(checkNotNull(sheet.confirmButton), checkNotNull(sheet.dismissButton))
            val lowest = actions.maxOf { it.bottomDp() }
            assertTrue("bottom padding ${sheetBottom - lowest}", sheetBottom - lowest >= 24f - 0.6f)
        }

    private fun View.bottomDp(): Float = boundsDp().bottom

    @Test
    fun aSheetPairsItsActionsEightApartAnd48High() =
        each(both) { activity, _ ->
            val sheet = activity.withSheet()
            val box = sheet.frame.boundsDp()
            val cancel = checkNotNull(sheet.dismissButton).boundsDp()
            val forget = checkNotNull(sheet.confirmButton).boundsDp()
            KitChecks.near("Cancel starts at the padding", cancel.left, box.left + 24f)
            KitChecks.near("Forget ends at the padding", box.right - forget.right, 24f)
            KitChecks.near("actions gap", forget.left - cancel.right, 8f)
            KitChecks.near("equal widths", forget.width(), cancel.width())
            KitChecks.near("actions height", forget.height(), 48f)
        }

    @Test
    fun aOneButtonSheetHasOneConfirmAsWideAsItsContent() =
        each(both) { activity, _ ->
            val sheet = activity.withSheet(oneButton = true)
            val box = sheet.frame.boundsDp()
            val forget = checkNotNull(sheet.confirmButton).boundsDp()
            assertNull("no dismiss button", sheet.dismissButton)
            KitChecks.near("Forget starts at the padding", forget.left, box.left + 24f)
            KitChecks.near("Forget ends at the padding", box.right - forget.right, 24f)
            KitChecks.near("Forget height", forget.height(), 48f)
        }

    @Test
    fun aSheetKeeps24BetweenItsTextAndItsActions() =
        each(both) { activity, _ ->
            val sheet = activity.withSheet()
            val body = sheet.textStartingWith("This app deletes")
            val top = checkNotNull(sheet.confirmButton).boundsDp().top
            KitChecks.near("text to actions", top - body.boundsDp().bottom, 24f)
        }

    @Test
    fun aSheetRejectsCoveredTouches() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            assertTrue("frame", sheet.frame.filterTouchesWhenObscured)
            assertTrue("window", checkNotNull(sheet.window).decorView.filterTouchesWhenObscured)
        }

    @Test
    fun aSheetPreselectsNothingAndHeadsWithItsTitle() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            assertNull("focused: ${sheet.currentFocus}", sheet.currentFocus)
            assertTrue("heading", sheet.titleView.isAccessibilityHeading)
            assertEquals("pane title", sheet.titleView.text.toString(), sheet.frame.accessibilityPaneTitle.toString())
        }

    @Test
    fun aSheetIsReadTitleThenTextThenButtonsInTreeOrder() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            val order = sheet.frame.allViews()
            val title = order.indexOf(sheet.titleView)
            val text = order.indexOf(sheet.textStartingWith("This app deletes"))
            val cancel = order.indexOf(checkNotNull(sheet.dismissButton))
            val forget = order.indexOf(checkNotNull(sheet.confirmButton))
            val inOrder = title in 0 until text && text < cancel && cancel < forget
            assertTrue("title $title, text $text, buttons $cancel and $forget", inOrder)
        }

    @Test
    fun aSheetWindowIsFlagSecureUnlessScreenshotsAreAllowed() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val target = instrumentation.targetContext
            assertTrue(ScreenCapture.setAllowed(target, false))
            val secure = flags(activity.withSheet())
            assertTrue("secure by default", secure and WindowManager.LayoutParams.FLAG_SECURE != 0)
            onMain { activity.sheet?.dismiss() }
            assertTrue(ScreenCapture.setAllowed(target, true))
            val open = flags(activity.withSheet())
            assertEquals("not secure when allowed", 0, open and WindowManager.LayoutParams.FLAG_SECURE)
        }

    private fun flags(sheet: KitSheet): Int = checkNotNull(sheet.window).attributes.flags

    @Test
    fun backClosesTheSheetAndActsAsCancel() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(SETTLE_MS)
            assertFalse("still showing", sheet.isShowing)
            assertEquals(listOf("Cancel"), activity.taps)
        }

    @Test
    fun aTapOnTheDimmedPageClosesTheSheetAndActsAsCancel() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            KitChecks.tapScreen(SCRIM_X_DP, SCRIM_Y_DP)
            Thread.sleep(SETTLE_MS)
            assertFalse("still showing", sheet.isShowing)
            assertEquals(listOf("Cancel"), activity.taps)
        }

    @Test
    fun backClosesAOneButtonSheetAndNothingIsConfirmed() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet(oneButton = true)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(SETTLE_MS)
            assertFalse("still showing", sheet.isShowing)
            assertTrue("something was tapped: ${activity.taps}", activity.taps.isEmpty())
        }

    @Test
    fun theSheetActionsClickAndThenTheSheetStays() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val sheet = activity.withSheet()
            onMain { checkNotNull(sheet.confirmButton).performClick() }
            assertEquals(listOf("Forget"), activity.taps)
            assertTrue("the caller closes the sheet, not the button", sheet.isShowing)
        }

    @Test
    fun theSheetConformsToTheTargetAndGapRules() =
        each(both) { activity, viewport ->
            val sheet = activity.withSheet()
            var boxes = emptyList<Box>()
            val decor = checkNotNull(sheet.window).decorView
            onMain { boxes = ViewTreeBoxes.collect(decor.findViewById(android.R.id.content), decor) }
            val findings = GeometryRules.check(boxes, viewport.widthDp.toFloat(), viewport.heightDp.toFloat())
            val broken = findings.filter { it.rule != ConformanceRule.MARGIN }
            assertTrue("sheet rules broken: $broken", broken.isEmpty())
            assertTrue("no targets measured", boxes.any { it.kind == Box.Kind.TARGET })
        }

    private companion object {
        const val SETTLE_MS = 700L
        const val SIX_S_MINUS_MS = 4_200L
        const val SIX_S_PLUS_MS = 1_700L

        /** The system's bottom bar is at most this high (three-button navigation), so a sheet ends within it. */
        private const val MAX_BAR_DP = 48f

        /** On the dimmed page below the status bar (a tap there goes to System UI: refused), above the sheet. */
        const val SCRIM_X_DP = 206f
        const val SCRIM_Y_DP = 120f
    }
}
