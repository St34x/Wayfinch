// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.MotionEvent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.service.NotificationPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch

/**
 * T1.23m guards: covered touches on every button of the screen (SAT-PL-42 with REV I-6 of T1.23l), "already in
 * progress" for another link's tap while an attempt runs (SAT-PL-49; REV/SEC I-1, QA 1 of T1.23l), the re-enrol
 * confirm of an enrolled phone (SAT-PL-4A) and no recents entry (SEC I-2 of the T1.23k gate).
 */
class EnrolGuardsInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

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
    fun satPl42_aCoveredTapOnEnrolSendsNothingAndChangesNothingAndAPlainTapSends() {
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            for (flag in COVERED) {
                touchWith(screen, flag)
                Thread.sleep(SETTLE_MS)
                assertEquals(0, starter.started.get())
                assertTrue(ScreenKit.enrolAt("good.example") in shown(screen))
            }
            touch(screen)
            eventually("the plain tap sends") { starter.started.get() == 1 }
        }
    }

    @Test
    fun satPl42_aCoveredTapOnContinueStaysAndAPlainTapLeaves() {
        starter.result = EnrolResult.Stored(QA_DEVICE_ID)
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            touch(screen)
            see(screen, str(R.string.app_action_continue))
            for (flag in COVERED) {
                touchWith(screen, flag)
                Thread.sleep(SETTLE_MS)
                assertEquals(Lifecycle.State.RESUMED, screen.state)
                assertTrue(str(R.string.app_action_continue) in shown(screen))
            }
            touch(screen)
            eventually("the plain tap leaves") { screen.state == Lifecycle.State.DESTROYED }
        }
    }

    @Test
    fun satPl49_anotherLinkWhileAnAttemptRunsShowsAlreadyInProgressAndSendsNothing() {
        starter.gate = CountDownLatch(1)
        openScreen(linkA).use { first ->
            awaitReady(first)
            touch(first)
            eventually("the first attempt") { starter.started.get() == 1 }
            openScreen(linkB).use { second ->
                awaitReady(second) // no marker reported: only the holder's guard stands
                touch(second)
                see(second, str(R.string.app_enrol_in_progress))
                Thread.sleep(SETTLE_MS)
                assertEquals(1, starter.started.get())
                assertFalse(shown(second).any { QA_FINGERPRINT in it }) // not attached to the other link's attempt
            }
            starter.gate.countDown() // the first screen is not read again: the second launch may have ended it
        }
        settleHolder()
        assertEquals(1, starter.started.get())
    }

    @Test
    fun satPl4A_anEnrolledPhoneSendsOnlyAfterTheReEnrolConfirm() {
        starter.enrolledPhone = true
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            assertTrue(str(R.string.app_enrol_reenrol_at, "good.example") in shown(screen))
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
            touch(screen)
            eventually("the confirmed tap sends") { starter.started.get() == 1 }
        }
    }

    @Test
    fun aPhoneNotEnrolledSendsOnTheFirstTapWithoutTheConfirm() {
        openScreen(linkA).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the first tap sends") { starter.started.get() == 1 }
            assertFalse(shown(screen).any { str(R.string.app_enrol_reenrol_confirm) in it })
        }
    }

    /** SEC-SPEC-06 (T1.376a, B3): planted negative: drop the other-server branch of `opening` -> the confirm shows. */
    @Test
    fun secSpec06_aLinkForAnotherServerWhileEnrolledIsRefusedWithNoConfirmAndNoAttempt() {
        starter.enrolledPhone = true
        starter.otherServerLink = true
        openScreen(linkA).use { screen ->
            see(screen, str(R.string.app_enrol_not_usable))
            assertFalse(ScreenKit.enrolAt("good.example") in shown(screen))
            touch(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
            assertFalse(shown(screen).any { str(R.string.app_enrol_reenrol_confirm) in it })
        }
    }

    /** SEC-SPEC-07 (T1.376a, I-03): an extra claiming "not enrolled" has no effect: the stored state sets the mode. */
    @Test
    fun secSpec07_anExtraNeverSetsTheModeTheStoredStateDoes() {
        starter.enrolledPhone = true
        val intent = ScreenKit.view(linkA).putExtra("reenrol", false).putExtra("enrolled", false)
        ActivityScenario.launch<EnrollActivity>(intent).use { screen ->
            awaitReady(screen)
            touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            Thread.sleep(SETTLE_MS)
            assertEquals("the confirm is never skipped", 0, starter.started.get())
        }
    }

    @Test
    fun theScreenIsLeftOutOfTheRecentsList() {
        val info =
            target.packageManager.getActivityInfo(
                ComponentName(target, EnrollActivity::class.java),
                PackageManager.ComponentInfoFlags.of(0),
            )
        assertTrue(info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }

    private fun touchWith(
        screen: ActivityScenario<EnrollActivity>,
        flag: Int,
    ) = screen.onActivity { activity ->
        val view = button(activity) ?: return@onActivity
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0 })
            val point = MotionEvent.PointerCoords()
            point.x = view.width / 2f
            point.y = view.height / 2f
            val event = MotionEvent.obtain(now, now, action, 1, props, arrayOf(point), 0, 0, 1f, 1f, 0, 0, 0, flag)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private companion object {
        val COVERED = listOf(MotionEvent.FLAG_WINDOW_IS_OBSCURED, MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)
    }
}
