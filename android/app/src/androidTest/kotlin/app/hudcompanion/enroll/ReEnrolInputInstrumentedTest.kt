// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import androidx.test.core.app.ActivityScenario
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.service.NotificationPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * T1.376a RE-1 step 2: the paste input of an enrolled phone (mode from the stored state, never an extra) shows the
 * `app_reenrol_title` title and the `app_reenrol_notice` notice above the hint; a phone that is not enrolled sees the
 * first-run title and no notice. Planted negative: the notice row fails while the mode is not passed to the input.
 */
class ReEnrolInputInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = PhasedStarter()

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
    fun anEnrolledPhoneSeesTheReEnrolTitleAndNoticeOnThePasteInput() {
        starter.enrolledPhone = true
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            see(screen, str(R.string.app_reenrol_title))
            assertTrue(shown(screen).any { str(R.string.app_reenrol_notice) in it })
            assertTrue(shown(screen).any { str(R.string.app_enrol_hint) in it })
            assertFalse(str(R.string.app_enrol_title) in shown(screen))
            assertEquals(0, starter.started.get())
        }
    }

    @Test
    fun aPhoneNotEnrolledSeesTheFirstRunTitleAndNoNotice() {
        starter.enrolledPhone = false
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            see(screen, str(R.string.app_enrol_title))
            Thread.sleep(SETTLE_MS)
            assertFalse(shown(screen).any { str(R.string.app_reenrol_notice) in it })
        }
    }
}
