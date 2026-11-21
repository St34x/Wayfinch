// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.CODE
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.WAIT_S
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.enrolAt
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.enroll.ScreenKit.views
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.NotificationPermissionRule
import app.hudcompanion.shell.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.23n: the paste input (SAT-PL-48: the same parse and confirm as a link, the primary clip cleared after the send,
 * success opens `MainActivity` and finishes) and the start-up check shown on the screen (a killed attempt's marker:
 * the failed state, zero attempts; a start-up `Stored`: no device-id text, then `MainActivity`).
 */
class EnrolPasteInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = StartupStarter()
    private val link = fragment(json("https://paste.example"))

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        starter.hold?.countDown()
        EnrolStarter.testStarter = null
    }

    @Test
    fun satPl48_aPastedLinkIsConfirmedSentAndItsClipClearedThenTheAppOpens() {
        starter.result = EnrolResult.Stored(DEVICE_ID)
        withMain { main ->
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
                awaitReady(screen)
                assertTrue("the paste input", showing(screen, R.string.app_enrol_hint))
                screen.onActivity { clips(it).setPrimaryClip(ClipData.newPlainText("enrol", link)) }
                assertEquals("the test can read the clip", link, onScreen(screen) { primary(it) })
                touch(screen) // "Paste"
                eventually("Enrol at the pasted host") { enrolAt("paste.example") in shown(screen) }
                awaitReady(screen)
                assertEquals("no attempt before the confirm", 0, starter.started.size)
                touch(screen)
                eventually("the success text") { shown(screen).any { DEVICE_ID in it } }
                assertEquals("the one parser output", listOf(ScreenKit.parsed(link)), starter.started.toList())
                assertNull("the clip of the pasted link after the send", onScreen(screen) { primary(it) })
                assertFalse("the code on the screen", shown(screen).any { CODE in it })
                assertTrue("the field is empty", onScreen(screen) { field(it).text.isEmpty() })
                touch(screen) // "Continue"
                assertNotNull("MainActivity opened", main(LONG_MS))
                eventually("the enrolment screen finished") { screen.state == Lifecycle.State.DESTROYED }
            }
        }
    }

    /**
     * B-1 of the T1.23n gates: the result arrives while another activity is on top (no window focus, so the clip reads
     * null); the clip is cleared once the screen has focus again.
     */
    @Test
    fun satPl48_aResultWithoutWindowFocusClearsTheClipOnceTheScreenHasFocusAgain() {
        starter.result = EnrolResult.Stored(DEVICE_ID)
        starter.hold = CountDownLatch(1)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            screen.onActivity { clips(it).setPrimaryClip(ClipData.newPlainText("enrol", link)) }
            touch(screen) // "Paste"
            eventually("Enrol at the pasted host") { enrolAt("paste.example") in shown(screen) }
            awaitReady(screen)
            touch(screen)
            eventually("the waiting text") { showing(screen, R.string.app_enrol_waiting) }
            screen.moveToState(Lifecycle.State.CREATED) // another activity on top: this screen has no window focus
            starter.hold?.countDown()
            eventually("the result in the background") { EnrolHolder.current()?.state is EnrolScreenState.Success }
            Thread.sleep(SETTLE_MS)
            screen.moveToState(Lifecycle.State.RESUMED)
            // a read before the focus returns gives null too (B-1), so the row reads only with focus
            eventually("the screen has window focus again") { onScreen(screen) { it.hasWindowFocus() } }
            eventually("the clip cleared once the screen has focus") { onScreen(screen) { primary(it) } == null }
            assertTrue("the success text", shown(screen).any { DEVICE_ID in it })
        }
    }

    @Test
    fun startup_aKilledAttemptsMarkerShowsTheFailedStateAndNothingIsSent() {
        starter.startup = EnrolResult.Failed
        withMain { main ->
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                eventually("the start-up failed text") { showing(screen, R.string.app_enrol_startup_failed) }
                val text = target.getString(R.string.app_enrol_startup_failed)
                assertTrue("a new link is asked for", text.contains("new enrolment link"))
                assertFalse("no confirm", onScreen(screen) { button(it)?.visibility == View.VISIBLE })
                touch(screen)
                screen.onActivity { button(it)?.performClick() }
                Thread.sleep(SETTLE_MS)
                assertFalse("never enrolled", showing(screen, R.string.app_enrol_enrolled))
                assertNull("no MainActivity", main(SHORT_MS))
            }
        }
        assertEquals("one start-up check", 1, starter.checks.get())
        assertEquals("attempts (each would call newEnrolmentKey)", 0, starter.started.size)
    }

    @Test
    fun startup_aStoredResultShowsNoDeviceIdAndOpensTheApp() {
        starter.startup = EnrolResult.Stored("")
        withMain { main ->
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                eventually("the enrolled text") { showing(screen, R.string.app_enrol_enrolled) }
                assertFalse("a device-id line", shown(screen).any { it.contains("device", ignoreCase = true) })
                awaitReady(screen)
                touch(screen) // "Continue"
                assertNotNull("MainActivity opened", main(LONG_MS))
            }
        }
        assertEquals(0, starter.started.size)
    }

    /** Runs [body] with a monitor on `MainActivity`; `main(ms)` waits that long for it and finishes what it found. */
    private fun withMain(body: ((Long) -> Activity?) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        try {
            body { ms -> monitor.waitForActivityWithTimeout(ms)?.also { it.finish() } }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun showing(
        screen: ActivityScenario<EnrollActivity>,
        text: Int,
    ): Boolean = shown(screen).any { target.getString(text) in it }

    private fun clips(activity: Activity): ClipboardManager = activity.getSystemService(ClipboardManager::class.java)

    private fun primary(activity: Activity): String? =
        clips(activity)
            .primaryClip
            ?.getItemAt(0)
            ?.coerceToText(activity)
            ?.toString()
            ?.takeIf { it.isNotEmpty() }

    private fun field(activity: Activity): EditText =
        views(activity.window.decorView).filterIsInstance<EditText>().single()

    /** Returns [startup] from the check, then [result] from an attempt; never touches the network or the Keystore. */
    private class StartupStarter : EnrolStarter {
        @Volatile var startup: EnrolResult? = null

        @Volatile var result: EnrolResult = EnrolResult.Failed

        /** When set, an attempt waits for it after the fingerprint (the result then arrives when the test says). */
        @Volatile var hold: CountDownLatch? = null
        val checks = AtomicInteger()
        val started = CopyOnWriteArrayList<EnrolmentPayload.Parsed>()

        override fun startupCheck(): EnrolResult? = startup.also { checks.incrementAndGet() }

        override fun inProgress(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started += parsed
            keyShown(FINGERPRINT)
            hold?.await(WAIT_S, TimeUnit.SECONDS)
            return result
        }
    }

    private companion object {
        const val FINGERPRINT = "5CD2 52FB 0CE8 9324"
        const val DEVICE_ID = "dev-t123n-48"
        const val SHORT_MS = 1_000L
        const val LONG_MS = WAIT_S * 1_000L
    }
}
