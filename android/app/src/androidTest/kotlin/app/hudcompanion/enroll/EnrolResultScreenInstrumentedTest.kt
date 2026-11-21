// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.WAIT_S
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.NotificationPermissionRule
import app.hudcompanion.shell.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.23l: the waiting and result states after the tap. SAT-PL-43 (`FLAG_SECURE` in the input, waiting and result
 * states), SAT-PL-4B (success shows the device id next to the fingerprint, opens `MainActivity`, finishes), the catch
 * rule (no exception message on the screen or in the log) and the `NoAnswer` text; plus the one process-wide attempt
 * that a recreated screen re-attaches to (REV/QA T1.23k: no state after the tap, rotation between tap and marker).
 */
class EnrolResultScreenInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = ResultStarter()
    private val link = fragment(json("https://good.example"))

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        starter.gate.countDown()
        EnrolStarter.testStarter = null
    }

    @Test
    fun satPl43_theWindowIsSecureInTheInputWaitingAndResultStates() {
        starter.gate = CountDownLatch(1)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            assertTrue("input state", secure(screen))
            touch(screen)
            eventually("the waiting state") { showing(screen, R.string.app_enrol_waiting) }
            assertTrue("waiting state", secure(screen))
            starter.gate.countDown()
            eventually("the result state") { showing(screen, R.string.app_enrol_failed) }
            assertTrue("result state", secure(screen))
        }
    }

    @Test
    fun waiting_showsTheKeyFingerprintAndARecreatedScreenReattachesWithoutASecondAttempt() {
        starter.gate = CountDownLatch(1)
        val line = target.getString(R.string.app_enrol_key_fingerprint, FINGERPRINT)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the fingerprint") { shown(screen).any { line in it } }
            assertTrue(showing(screen, R.string.app_enrol_waiting))
            screen.recreate() // a rotation: the attempt lives in the process-wide holder, not in the activity
            eventually("waiting after the recreate") { shown(screen).any { line in it } }
            touch(screen)
            starter.gate.countDown()
            eventually("the result on the recreated screen") { showing(screen, R.string.app_enrol_failed) }
        }
        assertEquals("attempts", 1, starter.started.get())
    }

    @Test
    fun satPl4B_successShowsTheDeviceIdNextToTheFingerprintOpensMainActivityAndFinishes() {
        starter.result = EnrolResult.Stored(DEVICE_ID)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        try {
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                awaitReady(screen)
                touch(screen)
                eventually("the success text") { shown(screen).any { DEVICE_ID in it && FINGERPRINT in it } }
                assertTrue("success state", secure(screen))
                touch(screen)
                val main = monitor.waitForActivityWithTimeout(TimeUnit.SECONDS.toMillis(WAIT_S))
                assertNotNull("MainActivity opened", main)
                eventually("the enrolment screen finished") { screen.state == Lifecycle.State.DESTROYED }
                main.finish()
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun catchRule_aStarterThatThrowsShowsTheFailedStateWithoutTheMessage() {
        for (thrown in listOf(IllegalStateException(PLANTED), CancellationException(PLANTED))) {
            starter.throws = thrown
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                awaitReady(screen)
                touch(screen)
                eventually("the failed state after ${thrown.javaClass.simpleName}") {
                    showing(screen, R.string.app_enrol_failed)
                }
                assertFalse("the message on the screen", shown(screen).any { PLANTED in it })
                assertEquals(Lifecycle.State.RESUMED, screen.state)
            }
        }
        assertFalse("the message in the log", logcat().contains(PLANTED))
    }

    @Test
    fun noAnswer_askNewLinkSaysToAskTheOperatorForANewLink() {
        starter.result = EnrolResult.AskNewLink
        val text = target.getString(R.string.app_enrol_ask_new_link)
        assertTrue(text.contains("ask the operator for a new enrolment link", ignoreCase = true))
        assertFalse(text.contains("try again", ignoreCase = true))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the new-link text") { showing(screen, R.string.app_enrol_ask_new_link) }
            assertTrue("result state", secure(screen))
        }
    }

    private fun showing(
        screen: ActivityScenario<EnrollActivity>,
        text: Int,
    ): Boolean = shown(screen).any { target.getString(text) in it }

    private fun secure(screen: ActivityScenario<EnrollActivity>): Boolean =
        onScreen(screen) { it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }

    private fun logcat(): String {
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "raw"))
        return process.inputStream.bufferedReader().use { it.readText() }
    }

    /** Reports [FINGERPRINT] as the key's, then waits for [gate] and returns [result] (or throws [throws]). */
    private class ResultStarter : EnrolStarter {
        @Volatile var gate = CountDownLatch(0)

        @Volatile var result: EnrolResult = EnrolResult.Failed

        @Volatile var throws: RuntimeException? = null
        val started = AtomicInteger()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started.incrementAndGet()
            keyShown(FINGERPRINT)
            throws?.let { throw it }
            check(gate.await(WAIT_S, TimeUnit.SECONDS)) { "the attempt was never released" }
            return result
        }
    }

    private companion object {
        const val FINGERPRINT = "5CD2 52FB 0CE8 9324"
        const val DEVICE_ID = "dev-t123l-4b"
        const val PLANTED = "plantedResultMessageT123l"
    }
}
