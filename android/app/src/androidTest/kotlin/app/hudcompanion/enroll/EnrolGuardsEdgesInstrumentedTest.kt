// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.touch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch

/**
 * QA T1.23m edges beside [EnrolGuardsInstrumentedTest]: a covered tap on the re-enrol confirm button (the one that
 * sends), a tap covered only at its start or only at its end, "already in progress" behind the confirm of an
 * enrolled phone, the same link opened twice, and a recreated screen that must not keep the confirm.
 */
class EnrolGuardsEdgesInstrumentedTest {
    private val starter = PhasedStarter()
    private val linkA = fragment(json("https://good.example"))
    private val linkB = fragment(json("https://other.example"))

    @Before
    fun setUp() {
        settleHolder()
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        starter.gate.countDown()
        settleHolder()
        EnrolStarter.testStarter = null
    }

    @Test
    fun satPl42_aCoveredTapOnTheReEnrolConfirmButtonSendsNothingAndAPlainTapSends() {
        starter.enrolledPhone = true
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            for (flag in COVERED) {
                tapWith(screen, flag, flag)
                Thread.sleep(SETTLE_MS)
                assertEquals(0, starter.started.get())
                assertTrue(str(R.string.app_enrol_reenrol_at, "good.example") in shown(screen))
            }
            touch(screen)
            eventually("the plain tap on the confirm sends") { starter.started.get() == 1 }
        }
    }

    @Test
    fun satPl42_aTapCoveredOnlyAtItsStartOrOnlyAtItsEndSendsNothing() {
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            for (flag in COVERED) {
                tapWith(screen, flag, 0) // the overlay was there at the start, gone at the end
                tapWith(screen, 0, flag) // the overlay appeared during the tap
            }
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
            assertTrue(ScreenKit.enrolAt("good.example") in shown(screen))
            touch(screen)
            eventually("the plain tap sends") { starter.started.get() == 1 }
        }
    }

    @Test
    fun satPl49_behindTheConfirmOfAnEnrolledPhoneAnotherLinkStillShowsAlreadyInProgress() {
        starter.enrolledPhone = true
        starter.gate = CountDownLatch(1)
        openScreen(linkA).use { first ->
            awaitReady(first)
            touch(first)
            touch(first)
            eventually("the first attempt") { starter.started.get() == 1 }
            openScreen(linkB).use { second ->
                awaitReady(second)
                touch(second)
                see(second, str(R.string.app_enrol_reenrol_confirm))
                touch(second)
                see(second, str(R.string.app_enrol_in_progress))
                Thread.sleep(SETTLE_MS)
                assertEquals(1, starter.started.get())
                assertFalse(shown(second).any { QA_FINGERPRINT in it })
            }
            starter.gate.countDown()
        }
        settleHolder()
        assertEquals(1, starter.started.get())
    }

    @Test
    fun satPl49_theSameLinkOpenedAgainStartsNoSecondAttempt() {
        starter.gate = CountDownLatch(1)
        openScreen(linkA).use { first ->
            awaitReady(first)
            touch(first)
            eventually("the first attempt") { starter.started.get() == 1 }
            openScreen(linkA).use { second ->
                // M45c: a new screen of the same link attaches to the held attempt at once (no tap, no button)
                see(second, str(R.string.app_enrol_waiting))
                touch(second)
                Thread.sleep(SETTLE_MS)
                assertEquals(1, starter.started.get())
            }
            starter.gate.countDown()
        }
        settleHolder()
        assertEquals(1, starter.started.get())
    }

    @Test
    fun satPl4A_aRecreatedScreenAsksForTheReEnrolConfirmAgain() {
        starter.enrolledPhone = true
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            screen.recreate()
            awaitReady(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
            assertTrue(ScreenKit.enrolAt("good.example") in shown(screen))
            touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
        }
    }

    /** A tap whose DOWN carries [downFlags] and whose UP carries [upFlags] (a covered window sets them per event). */
    private fun tapWith(
        screen: ActivityScenario<EnrollActivity>,
        downFlags: Int,
        upFlags: Int,
    ) = screen.onActivity { activity ->
        val view = button(activity) ?: return@onActivity
        val now = SystemClock.uptimeMillis()
        for ((action, flags) in listOf(MotionEvent.ACTION_DOWN to downFlags, MotionEvent.ACTION_UP to upFlags)) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
            val point = MotionEvent.PointerCoords()
            point.x = view.width / 2f
            point.y = view.height / 2f
            val event = MotionEvent.obtain(now, now, action, 1, props, arrayOf(point), 0, 0, 1f, 1f, 0, 0, 0, flags)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        // the system cancels a broken gesture: this row judges one tap, not a press left over for the next one
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        view.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private companion object {
        val COVERED = listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
    }
}
