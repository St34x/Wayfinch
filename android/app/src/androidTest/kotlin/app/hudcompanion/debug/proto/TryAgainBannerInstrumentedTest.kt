// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import app.hudcompanion.R
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.NotificationPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * T1.376b on the emulator, the pilot Home (`PrototypeActivity`) with the service running a link in `REENROL` or
 * `ACCESS_DENIED`: R3-4 one action card with "Try again" and "Enrol again" (card >= 164 dp, buttons >= 48 dp, 8 dp
 * apart, fully on screen); R3-5 Try again reaches the link once however often it is tapped, shows its progress, stays
 * disabled through the link's floor, then says it did not connect; R3-6 Enrol again opens PS-52, Cancel changes nothing
 * (`ReEnrolDialogCancelChangesNothingTest`, E100), Continue opens the paste input in re-enrol mode; SEC-SPEC-24 a
 * covered touch on Continue is ignored; R3-7 screenshots of Home at 412x915 and 360x640 dp with no raw code or enum
 * name in the banner or the dialog (PS-52 itself is always `FLAG_SECURE`, OPEN-S3-3, so it is checked by its texts and
 * its window flag). Planted negative: no obscured check on Continue -> the SEC-SPEC-24 row goes red.
 */
class TryAgainBannerInstrumentedTest : TryAgainBannerRig() {
    @get:Rule
    val notifications = NotificationPermissionRule()

    @Before
    fun setUp() = setUpRig()

    @After
    fun tearDown() = tearDownRig()

    private fun lapsed(state: LinkState = LinkState.REENROL) = Link(LinkStatus(state, started = true))

    @Test
    fun r34_aLapsedLinkShowsOneActionCardWithBothButtonsAtTheRecipeSizes() {
        val screen = home(lapsed())
        val card = banner(screen).card
        waitUntil("the lapsed banner") { card.view.isShown }
        var heights = emptyList<Float>()
        var gap = 0f
        var bottom = 0
        var screenBottom = 0
        instrumentation.runOnMainSync {
            heights = listOf(card.view, card.tryAgain, card.enrolAgain).map { it.height / density }
            val a = IntArray(2).also { card.tryAgain.getLocationOnScreen(it) }
            val b = IntArray(2).also { card.enrolAgain.getLocationOnScreen(it) }
            gap = (b[0] - (a[0] + card.tryAgain.width)) / density
            bottom = IntArray(2).also { card.view.getLocationOnScreen(it) }[1] + card.view.height
            screenBottom = screen.window.decorView.height
        }
        assertTrue("card ${heights[0]} dp", heights[0] >= CARD_MIN_DP)
        assertTrue("buttons $heights dp", heights.drop(1).all { it >= BUTTON_DP })
        assertTrue("gap $gap dp", gap >= GAP_DP)
        assertTrue("the card ends at $bottom of $screenBottom", bottom <= screenBottom)
        val texts = shownTexts(card.view)
        val keys =
            listOf(R.string.app_banner_lapsed_title, R.string.app_banner_try_again, R.string.app_banner_enrol_again)
        for (key in keys) {
            assertTrue("missing ${target.getString(key)}: $texts", target.getString(key) in texts)
        }
        assertNoRawCode(texts)
    }

    @Test
    fun r35_tryAgainReachesTheLinkOnceShowsProgressAndStaysDisabledThroughTheFloor() {
        waitUntil("the floor of an earlier row ended") { !TryAgain.home.busy() }
        val link = lapsed()
        val card = banner(home(link)).card
        waitUntil("the lapsed banner") { card.view.isShown }
        instrumentation.runOnMainSync { repeat(TAPS) { card.tryAgain.performClick() } }
        var disabled = false
        var progress = false
        instrumentation.runOnMainSync {
            disabled = !card.tryAgain.isEnabled
            progress = card.progress.visibility == View.VISIBLE
        }
        assertTrue("Try again is enabled while its attempt runs", disabled)
        assertTrue("no progress mark", progress)
        waitUntil("the attempt reached the link") { link.tries.get() == 1 }
        Thread.sleep(FLOOR_PART_MS)
        assertFalse("enabled inside the floor", enabled(card))
        waitUntil("enabled after the floor", FLOOR_WAIT_MS) { enabled(card) }
        assertEquals("tryAgain() calls for $TAPS taps", 1, link.tries.get())
        assertEquals("retryNow() in REENROL", 0, link.retries.get())
        assertTrue("no 'Still can't connect'", target.getString(R.string.app_retry_failed) in shownTexts(card.view))
        assertEquals("a stop", 0, link.stops.get())
        assertEquals("an enrolment", 0, starter.started.get())
    }

    @Test
    fun r35_accessDeniedTakesRetryNow() {
        waitUntil("the floor of an earlier row ended") { !TryAgain.home.busy() }
        val link = lapsed(LinkState.ACCESS_DENIED)
        val card = banner(home(link)).card
        waitUntil("the lapsed banner") { card.view.isShown }
        instrumentation.runOnMainSync { card.tryAgain.performClick() }
        waitUntil("retryNow reached the link") { link.retries.get() == 1 }
        assertEquals(0, link.tries.get())
    }

    /** E100 `ReEnrolDialogCancelChangesNothingTest`: Cancel closes PS-52; link, wish, Home state and identity stay. */
    @Test
    fun r36_cancelOnPs52ChangesNothing() {
        val link = lapsed()
        val screen = home(link)
        val before = controller.ui.value
        val monitor = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        val dialog = openDialog(screen)
        val texts = shownTexts(checkNotNull(dialog.window).decorView)
        assertTrue("$texts", target.getString(R.string.app_dialog_reenrol_title) in texts)
        assertTrue("$texts", target.getString(R.string.app_dialog_reenrol_body) in texts)
        assertNoRawCode(texts)
        instrumentation.runOnMainSync { button(dialog, cancelButton).performClick() }
        waitUntil("PS-52 closed") { !dialog.isShowing }
        Thread.sleep(SETTLE_MS)
        assertEquals("the enrolment screen opened", 0, monitor.hits)
        instrumentation.removeMonitor(monitor)
        assertEquals("Home's state changed", before, controller.ui.value)
        assertTrue("the wish changed", LinkWish(target).wanted)
        assertEquals(listOf(0, 0, 0, 0), listOf(link.stops, link.tries, link.retries, starter.started).map { it.get() })
    }

    @Test
    fun r36_continueOpensThePasteInputInReEnrolMode() {
        val link = lapsed()
        val screen = home(link)
        val monitor = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        val dialog = openDialog(screen)
        touch(button(dialog, continueButton), 0)
        val enrol = checkNotNull(monitor.waitForActivityWithTimeout(WAIT_MS)) { "Continue opened nothing" }
        keep(enrol)
        instrumentation.removeMonitor(monitor)
        assertNull("Continue passed a link", enrol.intent.data)
        assertNull("Continue passed extras", enrol.intent.extras)
        waitUntil("the paste input in re-enrol mode") { reEnrolInput(enrol) }
        assertEquals("the old link was stopped", 0, link.stops.get())
        assertEquals("an enrolment started", 0, starter.started.get())
        assertTrue(LinkWish(target).wanted)
    }

    @Test
    fun secSpec24_aCoveredTouchOnContinueIsIgnored() {
        val screen = home(lapsed())
        val monitor = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        val dialog = openDialog(screen)
        val go = button(dialog, continueButton)
        for (flag in listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) {
            touch(go, flag)
            Thread.sleep(SETTLE_MS)
            assertEquals("a covered touch ($flag) went through", 0, monitor.hits)
            assertTrue("a covered touch ($flag) closed PS-52", dialog.isShowing)
        }
        touch(go, 0)
        keep(checkNotNull(monitor.waitForActivityWithTimeout(WAIT_MS)) { "a plain touch opened nothing" })
        instrumentation.removeMonitor(monitor)
    }

    @Test
    fun r37_screenshotsAt412x915And360x640() {
        for ((width, height) in listOf(WIDE, SMALL)) {
            viewport(width, height)
            val screen = home(lapsed())
            val card = banner(screen).card
            waitUntil("the lapsed banner at ${width}x$height") { card.view.isShown }
            var fits = false
            instrumentation.runOnMainSync {
                val at = IntArray(2).also { card.enrolAgain.getLocationOnScreen(it) }
                fits = at[0] + card.enrolAgain.width <= screen.window.decorView.width
            }
            assertTrue("Enrol again is cut at ${width}x$height", fits)
            assertNoRawCode(shownTexts(card.view))
            shoot("home-lapsed-${width}x$height")
            val dialog = openDialog(screen)
            assertNoRawCode(shownTexts(checkNotNull(dialog.window).decorView))
            // OPEN-S3-3: PS-52 is always FLAG_SECURE, so a screenshot shows it black; its texts are asserted instead
            val flags = checkNotNull(dialog.window).attributes.flags
            assertTrue("PS-52 is not FLAG_SECURE", flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            instrumentation.runOnMainSync { dialog.dismiss() }
            instrumentation.runOnMainSync { screen.finish() }
            LinkServiceKit.stop() // the next viewport's Home gets its own running link
            Thread.sleep(SETTLE_MS)
        }
    }

    private fun enabled(card: TryAgainCard): Boolean {
        var on = false
        instrumentation.runOnMainSync { on = card.tryAgain.isEnabled }
        return on
    }

    /** UX-LINK-45: no close code, HTTP status or enum name in what the banner or the dialog shows. */
    private fun assertNoRawCode(texts: List<String>) {
        val raw = Regex("""\b(4\d{3}|401|403)\b|\b[A-Z]{2,}_[A-Z_]+\b|REENROL|DENIED""")
        assertTrue("raw code in $texts", texts.none { raw.containsMatchIn(it) })
    }

    private companion object {
        const val CARD_MIN_DP = 164f
        const val BUTTON_DP = 48f
        const val GAP_DP = 8f
        const val TAPS = 3
        const val FLOOR_PART_MS = 3_000L
        const val FLOOR_WAIT_MS = 6_000L
        val WIDE = 412 to 915
        val SMALL = 360 to 640
    }
}
