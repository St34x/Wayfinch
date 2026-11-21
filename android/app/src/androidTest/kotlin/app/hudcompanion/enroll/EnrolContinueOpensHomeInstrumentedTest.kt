// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.enroll.ScreenKit.WAIT_S
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.NotificationPermissionRule
import app.hudcompanion.ui.RouterTestHome
import app.hudcompanion.ui.ShellActivity
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * T1.382a (CODE-DIFF 13): "Continue" on the enrolment success screen opens Home in every build. Release used to close
 * the app there; now Continue starts the launcher slot, whose router (the same in every build) finds the stored
 * identity and opens the build's enrolled target. The debug variant walks the release configuration through
 * `RouterTestHome.name` (debug only, SEC S-2): the shell. Planted negative: an empty `shell_start_screen` makes
 * Continue open nothing -> no Home.
 */
class EnrolContinueOpensHomeInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    /** The attempt stores an identity (`Stored`); from then on the stores say enrolled. */
    private class StoredStarter : EnrolStarter {
        @Volatile private var enrolledNow = false

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolledNow

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            keyShown(FINGERPRINT)
            enrolledNow = true
            return EnrolResult.Stored(DEVICE_ID)
        }
    }

    @After
    fun tearDown() {
        EnrolStarter.testStarter = null
        RouterTestHome.name = null
    }

    @Test
    fun continueOnTheSuccessScreenOpensHome() {
        EnrolStarter.testStarter = StoredStarter()
        RouterTestHome.name = ShellActivity::class.java.name
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(ShellActivity::class.java.name, null, false)
        val link = fragment(json("https://good.example"))
        try {
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                awaitReady(screen)
                touch(screen)
                eventually("the success text") { shown(screen).any { DEVICE_ID in it } }
                touch(screen) // Continue
                val home = monitor.waitForActivityWithTimeout(TimeUnit.SECONDS.toMillis(WAIT_S))
                assertNotNull("Continue did not open Home", home)
                home.finish()
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private companion object {
        const val FINGERPRINT = "5CD2 52FB 0CE8 9324"
        const val DEVICE_ID = "dev-t1382a-continue"
    }
}
