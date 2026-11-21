// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.LinkChannel
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.NotificationPermissionRule
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * M45c on a device: the enrolment attempt survives Home. A real OkHttp POST goes to a local TLS server that holds the
 * answer [HOLD_S] seconds (more than 30 s); the tap starts `LinkService`, which must be a running foreground
 * service while the screen is stopped, and the screen the launcher opens afterwards
 * attaches to the held attempt without saved state. Under instrumentation the process is never cached or frozen, so
 * these rows prove the mechanism (a foreground service holds the attempt; the launcher's screen finds it), not the
 * platform's freeze itself; without the service they fail on the foreground-service check.
 */
class EnrolBackgroundInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val serverCert = HeldCertificate.Builder().addSubjectAlternativeName(HOST).build()
    private val server = MockWebServer()
    private lateinit var starter: HeldAnswerStarter
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
    private val opened = mutableListOf<Activity>()

    @Before
    fun setUp() {
        settleHolder()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(serverCert).build()
        server.useHttps(serverSide.sslSocketFactory(), false)
        server.enqueue(MockResponse().setResponseCode(OK).setBody("{}").setHeadersDelay(HOLD_S, TimeUnit.SECONDS))
        server.start(InetAddress.getByName(HOST), 0)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(serverCert.certificate).build()
        val client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .readTimeout(Duration.ofSeconds(ANSWER_S))
                .build()
        starter = HeldAnswerStarter(client)
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        // a held answer ends at once (no answer) instead of after the hold; a throw here would hide the body's failure
        runCatching { server.shutdown() }
        runCatching {
            within("no attempt still waiting", WAIT_S) { EnrolHolder.current()?.state !is EnrolScreenState.Waiting }
        }
        EnrolHolder.current()?.let { EnrolHolder.release(it) }
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        EnrolStarter.testStarter = null
    }

    @Test
    fun homeDuringTheWait_theLauncherScreenAttachesToTheWaitingAttemptAndShowsSuccess() {
        tapThenHome().use {
            val again = openFromLauncher()
            within("the waiting state on the launcher's screen", WAIT_S) { waiting() in texts(again).joinToString() }
            within("Success on the launcher's screen", ANSWER_S) { success() in texts(again) }
        }
        assertOneAttemptStoredAndTheServiceGone()
    }

    @Test
    fun answerWhileStopped_theLauncherScreenShowsTheStoredSuccess() {
        tapThenHome().use { first ->
            within("the answer while the screen is stopped", ANSWER_S) {
                EnrolHolder.current()?.state is EnrolScreenState.Success
            }
            assertEquals("the screen was not stopped when the answer came", Lifecycle.State.CREATED, first.state)
            val again = openFromLauncher()
            within("Success on the launcher's screen", WAIT_S) { success() in texts(again) }
        }
        assertOneAttemptStoredAndTheServiceGone()
    }

    @Test
    fun processDeath_theLauncherScreenAsksToRevokeTheListedDeviceAndSendsNothing() {
        starter.leftOver = EnrolResult.Failed // what the start-up check gives for a marker a kill left (T1.23h)
        assertNull("a held attempt in a fresh process", EnrolHolder.current())
        val again = openFromLauncher()
        val text = str(R.string.app_enrol_startup_failed)
        within("the revoke-and-new-link text", WAIT_S) { text in texts(again) }
        assertTrue("the text names the revoke", "revoke the listed device" in text)
        Thread.sleep(SETTLE_MS)
        assertEquals("requests after the restart", 0, server.requestCount)
        assertEquals("attempts after the restart", 0, starter.started.get())
        assertNull("the service runs without an attempt", linkService())
        assertFalse("a button that could send again", onMain { ScreenKit.button(again)?.visibility == View.VISIBLE })
    }

    @Test
    fun aRefusedServiceStartSendsNothingAndEndsTheAttempt() {
        val parsed = checkNotNull(ScreenKit.parsed(link())) { "the test link did not parse" }
        val run = checkNotNull(EnrolHolder.start(starter, parsed) { false })
        assertEquals(EnrolScreenState.AttemptFailed, run.state)
        Thread.sleep(SETTLE_MS)
        assertEquals("attempts after a refused start", 0, starter.started.get())
        assertEquals("requests after a refused start", 0, server.requestCount)
    }

    @Test
    fun twoTapsInARowStartOneAttemptAndOneRequest() {
        val screen = ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link()))
        ScreenKit.awaitReady(screen)
        ScreenKit.touch(screen)
        ScreenKit.touch(screen)
        assertNotNull("no request after the taps", server.takeRequest(WAIT_S, TimeUnit.SECONDS))
        Thread.sleep(SETTLE_MS)
        assertEquals("attempts after two taps", 1, starter.started.get())
        assertEquals("requests after two taps", 1, server.requestCount)
        assertTrue("no foreground LinkService after the taps", linkService()?.foreground == true)
        screen.close()
    }

    @Test
    fun satPl81_theWaitingNotificationIsOneFixedLineOnALowChannelWithNoIntentOrAction() {
        val shown = LinkService.waitingNotification(target)
        assertEquals(LinkChannel.ID_QUIET, shown.channelId) // the badge setting is off by default
        assertEquals(str(R.string.app_link_waiting), shown.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertNull("a text line", shown.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull("a tap intent", shown.contentIntent)
        assertNull("a delete intent", shown.deleteIntent)
        assertNull("a full-screen intent", shown.fullScreenIntent)
        assertEquals("actions", 0, shown.actions?.size ?: 0)
        assertEquals(Notification.VISIBILITY_PUBLIC, shown.visibility)
        val channel = target.getSystemService(NotificationManager::class.java).getNotificationChannel(shown.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    /** Opens the link, taps once, waits for the held request, presses Home; the service must keep the attempt. */
    private fun tapThenHome(): ActivityScenario<EnrollActivity> {
        val screen = ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link()))
        ScreenKit.awaitReady(screen)
        ScreenKit.touch(screen)
        assertNotNull("no request after the tap", server.takeRequest(WAIT_S, TimeUnit.SECONDS))
        target.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(NEW_TASK))
        within("the screen stopped by Home", WAIT_S) { screen.state == Lifecycle.State.CREATED }
        Thread.sleep(STOPPED_MS)
        assertTrue("no foreground LinkService while the screen is stopped", linkService()?.foreground == true)
        assertTrue("the attempt is not held", EnrolHolder.current()?.state is EnrolScreenState.Waiting)
        return screen
    }

    /** The launcher icon's intent, as the launcher sends it; returns the enrolment screen it ends on. */
    private fun openFromLauncher(): Activity {
        val enrol = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false).also { monitors += it }
        val launch = checkNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName)) { "no icon" }
        target.startActivity(launch.addFlags(NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        val screen = checkNotNull(enrol.waitForActivityWithTimeout(OPEN_MS)) { "the launcher opened no enrol screen" }
        opened += screen
        return screen
    }

    private fun assertOneAttemptStoredAndTheServiceGone() {
        assertEquals("attempts", 1, starter.started.get())
        assertEquals("stored answers", 1, starter.stored.get())
        assertEquals("requests", 1, server.requestCount)
        within("the service stopped after the answer", WAIT_S) { linkService() == null }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun linkService(): ActivityManager.RunningServiceInfo? =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .firstOrNull { it.service.className == LinkService::class.java.name }

    private fun texts(activity: Activity): List<String> =
        onMain {
            ScreenKit
                .views(activity.window.decorView)
                .filterIsInstance<TextView>()
                .filter { it.visibility == View.VISIBLE }
                .map { it.text.toString() }
        }

    private fun <T> onMain(read: () -> T): T {
        val out = AtomicReference<T>()
        instrumentation.runOnMainSync { out.set(read()) }
        return out.get()
    }

    private fun waiting() = str(R.string.app_enrol_waiting)

    private fun success() = str(R.string.app_enrol_success, DEVICE_ID, FINGERPRINT)

    private fun link() = ScreenKit.fragment(ScreenKit.json("https://$HOST:${server.port}"))

    private fun within(
        what: String,
        seconds: Long,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(seconds)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    /** A real OkHttp POST to `parsed.origin + /enroll`; a `200` counts as stored (the emulator has no HARDWARE key). */
    private class HeldAnswerStarter(
        private val client: OkHttpClient,
    ) : EnrolStarter {
        @Volatile var leftOver: EnrolResult? = null
        val started = AtomicInteger()
        val stored = AtomicInteger()

        override fun startupCheck(): EnrolResult? = leftOver

        override fun inProgress(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started.incrementAndGet()
            keyShown(FINGERPRINT)
            val post =
                Request
                    .Builder()
                    .url(parsed.origin + "/enroll")
                    .post("{}".toRequestBody(JSON))
                    .build()
            val code = runCatching { client.newCall(post).execute().use { it.code } }.getOrNull()
            return when (code) {
                null -> EnrolResult.AskNewLink
                OK -> EnrolResult.Stored(DEVICE_ID).also { stored.incrementAndGet() }
                else -> EnrolResult.Failed
            }
        }
    }

    private companion object {
        const val HOST = "localhost"
        const val OK = 200
        const val HOLD_S = 35L
        const val ANSWER_S = 120L
        const val WAIT_S = 20L
        const val STOPPED_MS = 3_000L
        const val SETTLE_MS = 2_000L
        const val OPEN_MS = 15_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
        const val NEW_TASK = Intent.FLAG_ACTIVITY_NEW_TASK
        const val FINGERPRINT = "M45C 0000 0000 0001"
        const val DEVICE_ID = "dev-m45c"
        val JSON = "application/json".toMediaType()
    }
}
