// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.content.ClipData
import android.content.Intent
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
 * QA T1.376a, SEC-SPEC-07 from the spec text: "another app sends an explicit intent to EnrollActivity with the
 * re-enrol extra (with and without a payload in data/ClipData), Then the extra has no effect: the mode comes from the
 * stored state, PS-52 and the confirm screen are never skipped, nothing is created."
 */
class QaSecSpec07InstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = PhasedStarter()
    private val link = ScreenKit.fragment(ScreenKit.json("https://good.example"))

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

    private fun hostile(intent: Intent): Intent {
        EXTRAS.forEach { key -> intent.putExtra(key, true).putExtra("$key.value", "true") }
        return intent
    }

    @Test
    fun secSpec07_anExtraOnANotEnrolledPhoneNeverMakesItReEnrol() {
        starter.enrolledPhone = false
        val intent = hostile(Intent(ScreenKit.target, EnrollActivity::class.java))
        ActivityScenario.launch<EnrollActivity>(intent).use { screen ->
            see(screen, str(R.string.app_enrol_title))
            Thread.sleep(SETTLE_MS)
            assertFalse(shown(screen).any { str(R.string.app_reenrol_notice) in it })
            assertFalse(str(R.string.app_reenrol_title) in shown(screen))
            assertEquals(0, starter.started.get())
        }
    }

    @Test
    fun secSpec07_anExtraOnAnEnrolledPhoneWithAClipDataPayloadStillShowsTheInputAndSendsNothing() {
        starter.enrolledPhone = true
        val intent = hostile(Intent(ScreenKit.target, EnrollActivity::class.java))
        intent.clipData = ClipData.newPlainText("x", link)
        ActivityScenario.launch<EnrollActivity>(intent).use { screen ->
            see(screen, str(R.string.app_reenrol_title)) // the stored state decides: re-enrol mode, paste input
            assertTrue(shown(screen).any { str(R.string.app_enrol_hint) in it })
            Thread.sleep(SETTLE_MS)
            assertEquals("nothing is created or sent", 0, starter.started.get())
        }
    }

    @Test
    fun secSpec07_anExtraWithALinkInDataOnAnEnrolledPhoneStillNeedsTheReEnrolConfirm() {
        starter.enrolledPhone = true
        val intent = hostile(ScreenKit.view(link))
        ActivityScenario.launch<EnrollActivity>(intent).use { screen ->
            ScreenKit.eventually("the host screen") { ScreenKit.enrolAt("good.example") in shown(screen) }
            ScreenKit.touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            Thread.sleep(SETTLE_MS)
            assertEquals("the confirm is never skipped", 0, starter.started.get())
        }
    }

    @Test
    fun secSpec07_anExtraOnANotEnrolledPhoneWithALinkStillShowsTheHostScreenFirst() {
        starter.enrolledPhone = false
        val intent = hostile(ScreenKit.view(link))
        ActivityScenario.launch<EnrollActivity>(intent).use { screen ->
            ScreenKit.eventually("the host screen") { ScreenKit.enrolAt("good.example") in shown(screen) }
            Thread.sleep(SETTLE_MS)
            assertEquals("no send before the tap", 0, starter.started.get())
        }
    }

    @Test
    fun secSpec06_enrolledPhoneRefusesALinkForAnotherServerAndSendsNothing() {
        starter.enrolledPhone = true
        starter.otherServerLink = true
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            see(screen, str(R.string.app_enrol_not_usable))
            ScreenKit.touch(screen)
            Thread.sleep(SETTLE_MS)
            assertEquals(0, starter.started.get())
            assertFalse(shown(screen).any { str(R.string.app_enrol_reenrol_confirm) in it })
        }
    }

    @Test
    fun secSpec06_enrolledPhoneStillConfirmsALinkForTheSameServer() {
        starter.enrolledPhone = true
        starter.otherServerLink = false
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.eventually("the host screen") { ScreenKit.enrolAt("good.example") in shown(screen) }
            ScreenKit.touch(screen)
            see(screen, str(R.string.app_enrol_reenrol_confirm))
            assertEquals(0, starter.started.get())
        }
    }

    private companion object {
        val EXTRAS =
            listOf("reenrol", "re_enrol", "reEnrol", "enrolled", "mode", "app.hudcompanion.REENROL", "skip_confirm")
    }
}
