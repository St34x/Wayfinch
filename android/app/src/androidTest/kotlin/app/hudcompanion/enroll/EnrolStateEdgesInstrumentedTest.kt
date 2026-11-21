// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.os.Bundle
import android.os.Parcel
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.CODE
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.enroll.ScreenKit.views
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.service.NotificationPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch

/**
 * QA T1.23l, user level: a configuration change in each state, a second screen while an attempt is pending, the holder
 * after the screen was destroyed, the saved state, `FLAG_SECURE` in every state, the catch rule, and the texts of the
 * result states. Every row ends its attempt in `tearDown` so the process-wide holder starts empty for the next row.
 */
class EnrolStateEdgesInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = PhasedStarter()
    private val link = fragment(json("https://good.example"))

    @Before
    fun setUp() {
        settleHolder() // an attempt of an earlier row may still be ending
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        starter.gate.countDown()
        starter.checkGate.countDown()
        settleHolder()
        EnrolStarter.testStarter = null
    }

    @Test
    fun aConfigurationChangeInWaitingKeepsTheStateTheFlagAndTheOneAttempt() {
        starter.gate = CountDownLatch(1)
        val line = str(R.string.app_enrol_key_fingerprint, QA_FINGERPRINT)
        openScreen(link).use { screen ->
            tap(screen)
            see(screen, line)
            repeat(2) {
                screen.recreate()
                see(screen, line)
                assertTrue(shown(screen).any { str(R.string.app_enrol_waiting) in it })
                assertTrue("waiting after a change", isSecure(screen))
                assertTrue("a button while waiting", onScreen(screen) { button(it)?.visibility != View.VISIBLE })
            }
            starter.gate.countDown()
            see(screen, str(R.string.app_enrol_failed))
        }
        assertEquals("attempts", 1, starter.started.get())
    }

    @Test
    fun aConfigurationChangeInSuccessAndInFailedKeepsTheResultAndStartsNothing() {
        for (result in listOf(EnrolResult.Stored(QA_DEVICE_ID), EnrolResult.Failed)) {
            starter.started.set(0)
            starter.result = result
            val stored = result is EnrolResult.Stored
            val expected = if (stored) successText() else str(R.string.app_enrol_failed)
            openScreen(link).use { screen ->
                tap(screen)
                see(screen, expected)
                screen.recreate()
                see(screen, expected)
                assertTrue("result state after a change", isSecure(screen))
                if (!stored) touch(screen) // a failed screen has no button; a tap must start nothing
                val shownButton = onScreen(screen) { button(it)?.visibility == View.VISIBLE }
                assertEquals("button after a change", stored, shownButton)
            }
            assertEquals("attempts after the change", 1, starter.started.get())
        }
    }

    @Test
    fun aSecondScreenWhileAnAttemptIsPendingStartsNoSecondAttempt() {
        starter.gate = CountDownLatch(1)
        openScreen(link).use { first ->
            tap(first)
            see(first, str(R.string.app_enrol_waiting))
            // a fresh instance: its own intent, no saved state
            openScreen(link).use { second ->
                touch(second) // M45c: the fresh screen attached at once; the tap finds no button
                see(second, str(R.string.app_enrol_waiting))
                second.onActivity { button(it)?.performClick() }
                Thread.sleep(ScreenKit.SETTLE_MS)
                assertEquals("attempts with two screens", 1, starter.started.get())
                starter.gate.countDown()
                see(second, str(R.string.app_enrol_failed))
            }
        }
        assertEquals("attempts at the end", 1, starter.started.get())
    }

    @Test
    fun theHolderKeepsTheAttemptWhenItsScreenIsDestroyedAndAFreshScreenAttachesToIt() {
        starter.gate = CountDownLatch(1)
        openScreen(link).use { first ->
            tap(first)
            see(first, str(R.string.app_enrol_waiting))
        } // the screen is destroyed while the attempt runs
        assertTrue("held while running", EnrolHolder.current()?.state is EnrolScreenState.Waiting)
        openScreen(link).use { second ->
            touch(second) // M45c: the fresh screen attached at once; the tap finds no button
            see(second, str(R.string.app_enrol_waiting))
            assertEquals("attempts after the destroy", 1, starter.started.get())
            starter.gate.countDown()
            see(second, str(R.string.app_enrol_failed))
        }
        assertNull("an ended attempt is left with its screen", EnrolHolder.current())
        // a later, separate tap is a new attempt
        openScreen(link).use { third ->
            tap(third)
            see(third, str(R.string.app_enrol_failed))
        }
        assertEquals("attempts in the end", 2, starter.started.get())
    }

    @Test
    fun theSavedStateHoldsOnlyTheRunNumberInWaitingSuccessAndFailed() {
        val secrets = listOf(CODE, ScreenKit.pin(), link.substringAfter('#'), link, QA_DEVICE_ID, QA_FINGERPRINT)
        val cases = listOf(null to true, EnrolResult.Stored(QA_DEVICE_ID) to false, EnrolResult.Failed to false)
        for ((result, waits) in cases) {
            starter.gate = CountDownLatch(if (waits) 1 else 0)
            result?.let { starter.result = it }
            openScreen(link).use { screen ->
                tap(screen)
                eventually("the state") { (EnrolHolder.current()?.state is EnrolScreenState.Waiting) == waits }
                if (waits) see(screen, str(R.string.app_enrol_key_fingerprint, QA_FINGERPRINT))
                val state = Bundle()
                val parcel = Parcel.obtain()
                screen.onActivity {
                    InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, state)
                    parcel.writeBundle(state)
                }
                val hit = secrets.filter { holds(parcel.marshall(), it) }
                parcel.recycle()
                assertEquals("payload or screen text in the saved state of $result", emptyList<String>(), hit)
                assertTrue("the run number is an int", state.getInt("enrol_run") > 0)
                starter.gate.countDown()
            }
            settleHolder()
        }
    }

    @Test
    fun theWindowIsSecureInEveryStateOfTheScreen() {
        starter.checkGate = CountDownLatch(1)
        // right after the launch: the start-up check has not returned
        openScreen(link).use { screen ->
            assertTrue("before the check", isSecure(screen))
            starter.checkGate.countDown()
            awaitReady(screen)
            assertTrue("ready", isSecure(screen))
        }
        openScreen(fragment("{}")).use { assertTrue("not usable", isSecure(it)) }
        starter.busy = true
        openScreen(link).use { screen ->
            see(screen, str(R.string.app_enrol_in_progress))
            assertTrue("in progress", isSecure(screen))
        }
        starter.busy = false
        starter.checkThrows = IllegalStateException(QA_PLANTED)
        openScreen(link).use { screen ->
            see(screen, str(R.string.app_enrol_storage_error))
            assertTrue("storage error", isSecure(screen))
        }
        starter.checkThrows = null
        for (result in listOf(EnrolResult.NotUsable, EnrolResult.AskNewLink, EnrolResult.Stored(QA_DEVICE_ID))) {
            starter.result = result
            openScreen(link).use { screen ->
                tap(screen)
                eventually("an ended attempt") { EnrolHolder.current()?.state !is EnrolScreenState.Waiting }
                eventually("the result on screen") { allText(screen).none { str(R.string.app_enrol_waiting) in it } }
                assertTrue("$result", isSecure(screen))
            }
            settleHolder()
        }
    }

    @Test
    fun noThrownMessageReachesTheScreenOrTheLog() {
        val loud =
            object : RuntimeException("quiet") {
                override fun toString() = QA_PLANTED
            }
        val chained = RuntimeException("outer", IllegalStateException(QA_PLANTED))
        val messages = listOf(IllegalStateException(QA_PLANTED), chained, loud)
        val thrown = messages + listOf(AssertionError(QA_PLANTED), NullPointerException())
        for (error in thrown) {
            starter.throwsAfterTap = error
            openScreen(link).use { screen ->
                tap(screen)
                see(screen, str(R.string.app_enrol_failed))
                assertFalse("on screen after ${error.javaClass}", allText(screen).any { QA_PLANTED in it })
            }
            settleHolder()
        }
        starter.throwsAfterTap = null
        starter.checkThrows = IllegalStateException(QA_PLANTED)
        openScreen(link).use { screen ->
            see(screen, str(R.string.app_enrol_storage_error))
            assertFalse("on screen after the start-up check", allText(screen).any { QA_PLANTED in it })
        }
        assertFalse("the message in the log", logcat().contains(QA_PLANTED))
    }

    @Test
    fun theResultTextsAreTheFixedLinesAndStoredShowsTheDeviceIdAndTheFingerprintTogether() {
        starter.result = EnrolResult.AskNewLink
        openScreen(link).use { screen ->
            tap(screen)
            see(screen, str(R.string.app_enrol_ask_new_link))
            assertTrue(str(R.string.app_enrol_ask_new_link) in shown(screen))
            assertFalse("a button on the new-link screen", onScreen(screen) { button(it)?.visibility == View.VISIBLE })
            assertFalse("try again", shown(screen).any { "try again" in it.lowercase() })
        }
        settleHolder()
        starter.result = EnrolResult.Stored(QA_DEVICE_ID)
        openScreen(link).use { screen ->
            tap(screen)
            see(screen, successText())
            assertTrue("one text with both", successText() in shown(screen))
            val label = str(R.string.app_action_continue)
            val enabled = onScreen(screen) { a -> button(a)?.let { it.isEnabled && it.text == label } }
            assertEquals("Continue enabled", true, enabled)
        }
    }

    private fun successText() = str(R.string.app_enrol_success, QA_DEVICE_ID, QA_FINGERPRINT)

    private fun tap(screen: ActivityScenario<EnrollActivity>) {
        awaitReady(screen)
        touch(screen)
    }

    /** Every text and content description in the window. */
    private fun allText(screen: ActivityScenario<EnrollActivity>): List<String> =
        onScreen(screen) { a ->
            views(a.window.decorView).flatMap { v ->
                listOfNotNull((v as? TextView)?.text?.toString(), v.contentDescription?.toString())
            }
        }
}
