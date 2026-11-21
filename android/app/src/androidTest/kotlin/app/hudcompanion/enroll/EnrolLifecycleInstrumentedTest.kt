// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.os.Bundle
import android.os.Parcel
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.CODE
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CountDownLatch

/**
 * QA T1.23k, user level: rotation and process-restart paths, taps that bypass the disabled button, the storage error
 * paths, what the saved state and the app's files hold, and the shipped starter against a host the phone does not pin.
 */
class EnrolLifecycleInstrumentedTest {
    private val starter = ScriptedStarter()
    private val link = fragment(json("https://good.example"))
    private val host = "good.example"

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        EnrolStarter.testStarter = null
    }

    @Test
    fun aRecreatedScreenParsesTheLinkAgainShowsTheSameHostAndOneTapSendsOnce() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            screen.recreate() // what a rotation or a process restart does: the intent survives, the activity does not
            awaitReady(screen)
            assertTrue(ScreenKit.enrolAt(host) in shown(screen))
            touch(screen)
            eventually("the one attempt") { starter.started.size == 1 }
            touch(screen)
            Thread.sleep(SETTLE_MS)
        }
        assertEquals(listOf(ScreenKit.parsed(link)), starter.started.toList())
    }

    @Test
    fun aScreenRecreatedBeforeTheCheckReturnedStaysDisabledUntilItReturned() {
        starter.checkGate = CountDownLatch(1)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            eventually("the host") { ScreenKit.enrolAt(host) in shown(screen) }
            screen.recreate()
            eventually("the host after the recreate") { ScreenKit.enrolAt(host) in shown(screen) }
            touch(screen)
            screen.onActivity { button(it)?.performClick() }
            Thread.sleep(SETTLE_MS)
            assertEquals("a tap before the check returned", emptyList<Any>(), starter.started.toList())
            starter.checkGate.countDown()
            awaitReady(screen)
            touch(screen)
            eventually("the one attempt") { starter.started.size == 1 }
            Thread.sleep(SETTLE_MS)
        }
        assertEquals(1, starter.started.size)
    }

    @Test
    fun aScreenRecreatedWhileAnAttemptRunsReattachesToItAndSendsNothingMore() {
        starter.startGate = CountDownLatch(1)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the first attempt") { starter.started.size == 1 }
            screen.recreate()
            // T1.23l: the recreated screen re-attaches to the process-wide attempt and shows its waiting state
            val text = target.getString(R.string.app_enrol_waiting)
            eventually("the waiting text after the recreate") { shown(screen).any { text in it } }
            touch(screen)
            screen.onActivity { button(it)?.performClick() }
            Thread.sleep(SETTLE_MS)
            assertTrue(onScreen(screen) { button(it)?.visibility != View.VISIBLE })
            starter.startGate.countDown()
            Thread.sleep(SETTLE_MS)
        }
        assertEquals("a second attempt after the recreate", 1, starter.started.size)
    }

    @Test
    fun aClickThatBypassesTheDisabledButtonStartsNothingBeforeTheCheckAndOnceAfter() {
        starter.checkGate = CountDownLatch(1)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            eventually("the host") { ScreenKit.enrolAt(host) in shown(screen) }
            // an accessibility service clicks a disabled button through performClick
            screen.onActivity { activity -> repeat(CLICKS) { button(activity)?.performClick() } }
            Thread.sleep(SETTLE_MS)
            assertEquals("a click before the check returned", emptyList<Any>(), starter.started.toList())
            starter.checkGate.countDown()
            awaitReady(screen)
            screen.onActivity { activity -> repeat(CLICKS) { button(activity)?.performClick() } }
            eventually("the attempt") { starter.started.isNotEmpty() }
            Thread.sleep(SETTLE_MS)
        }
        assertEquals("clicks in one UI turn", 1, starter.started.size)
    }

    @Test
    fun aStarterThatThrowsInTheProbeOrAfterTheTapShowsAFixedErrorWithoutTheMessage() {
        val text = target.getString(R.string.app_enrol_storage_error)
        starter.pendingThrows = IllegalStateException(PLANTED)
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            eventually("the error from the probe") { text in shown(screen) }
            assertEquals(Lifecycle.State.RESUMED, screen.state)
        }
        starter.pendingThrows = null
        starter.startThrows = IllegalStateException(PLANTED)
        val failed = target.getString(R.string.app_enrol_failed) // T1.23l: after the tap, the failed state
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the error after the tap") { failed in shown(screen) }
            assertFalse(shown(screen).any { PLANTED in it })
            assertEquals(Lifecycle.State.RESUMED, screen.state)
        }
        assertFalse("the message in the log", logcat().contains(PLANTED))
    }

    @Test
    fun theSavedStateAndTheAppFilesNeverHoldTheCodeOrThePin() {
        // the decoded code and pin, and the fragment of the link as it travels (base64 hides both from a text search)
        val secrets = listOf(CODE, ScreenKit.pin(), link.substringAfter('#'))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            awaitReady(screen)
            touch(screen)
            eventually("the attempt") { starter.started.size == 1 }
            val saved = Parcel.obtain()
            screen.onActivity { activity ->
                val state = Bundle()
                InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(activity, state)
                saved.writeBundle(state)
            }
            assertFalse("the saved state holds the payload", holds(saved.marshall(), secrets))
            saved.recycle()
        }
        val leaks =
            target.dataDir
                .walkTopDown()
                .filter { it.isFile }
                .filter { holds(runCatching { it.readBytes() }.getOrDefault(ByteArray(0)), secrets) }
        assertEquals("files holding the payload", emptyList<String>(), leaks.map { it.path }.toList())
    }

    @Test
    fun theShippedStarterNeverSendsToAHostThePhoneDoesNotPinAndLeavesNoMarker() {
        EnrolStarter.testStarter = null // the production starter, the real facade; the host below is not pinned
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(cert).build()
        MockWebServer().use { server ->
            server.useHttps(serverSide.sslSocketFactory(), false)
            server.enqueue(MockResponse().setResponseCode(UNAVAILABLE))
            server.start(InetAddress.getByName("localhost"), 0)
            val unpinned = fragment(json("https://localhost:${server.port}"))
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(unpinned)).use { screen ->
                awaitReady(screen)
                touch(screen)
                Thread.sleep(SETTLE_MS * 2)
                assertEquals(Lifecycle.State.RESUMED, screen.state)
            }
            assertEquals("requests that reached the unpinned host", 0, server.requestCount)
        }
        assertFalse("a marker left by the refused attempt", EnrolEntry.get(target).hasPendingMarker())
    }

    private fun holds(
        bytes: ByteArray,
        secrets: List<String>,
    ): Boolean =
        secrets.any { secret ->
            val haystack = String(bytes, Charsets.ISO_8859_1)
            listOf(Charsets.UTF_8, Charsets.UTF_16LE).any {
                haystack.contains(String(secret.toByteArray(it), Charsets.ISO_8859_1))
            }
        }

    private fun logcat(): String {
        val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "raw"))
        return process.inputStream.bufferedReader().use { it.readText() }
    }

    private companion object {
        const val PLANTED = "plantedQaMessageT123k"
        const val CLICKS = 5
        const val UNAVAILABLE = 503
    }
}
