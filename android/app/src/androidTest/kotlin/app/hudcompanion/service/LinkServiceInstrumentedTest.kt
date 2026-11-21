// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.PrototypeActivity
import okhttp3.OkHttpClient
import okhttp3.Request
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
import org.junit.Test
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.343 on a device: `LinkService` owns the link. The test session stands in for the variant's link (a debuggable
 * build has no enrolled link, SEC R4): its `open` sends one real request that a local server holds [HOLD_S] seconds,
 * like a link waiting for the server. The screen only asks the service to start; Home, the screen finishing and the
 * sticky restart must leave the session open, and only `Stop` closes it.
 */
class LinkServiceInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val serverCert = HeldCertificate.Builder().addSubjectAlternativeName(HOST).build()
    private val server = MockWebServer()
    private lateinit var session: HeldSession

    @Before
    fun setUp() {
        val serverSide = HandshakeCertificates.Builder().heldCertificate(serverCert).build()
        server.useHttps(serverSide.sslSocketFactory(), false)
        server.start(InetAddress.getByName(HOST), 0)
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(serverCert.certificate).build()
        val client =
            OkHttpClient
                .Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
                .readTimeout(Duration.ofSeconds(ANSWER_S))
                .build()
        session = HeldSession(client)
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { LinkService.stop(target) }
        runCatching { within("the service gone", WAIT_S) { linkService() == null } }
        runCatching { server.shutdown() }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
    }

    @Test
    fun homeDuringAHeldServerRequest_theServiceKeepsTheLinkAndTheAnswerArrives() {
        server.enqueue(MockResponse().setBody("up").setHeadersDelay(HOLD_S, TimeUnit.SECONDS))
        session.url = "https://$HOST:${server.port}/"
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use { screen ->
            within("the session opened by the screen's start", WAIT_S) { session.opens.get() == 1 }
            assertNotNull("no request from the link", server.takeRequest(WAIT_S, TimeUnit.SECONDS))
            home()
            within("the screen stopped by Home", WAIT_S) { screen.state == Lifecycle.State.CREATED }
            Thread.sleep(STOPPED_MS)
            assertTrue("no foreground LinkService behind Home", linkService()?.foreground == true)
            within("the held answer while the screen is stopped", ANSWER_S) { session.answers.get() == 1 }
            assertEquals("the link was closed behind Home", 0, session.closes.get())
        }
    }

    @Test
    fun theLinkSurvivesTheScreenFinishingAndStopClosesIt() {
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use { screen ->
            within("the session opened", WAIT_S) { session.opens.get() == 1 }
            screen.onActivity { it.finish() }
            within("the screen destroyed", WAIT_S) { screen.state == Lifecycle.State.DESTROYED }
        }
        Thread.sleep(STOPPED_MS)
        assertTrue("no foreground LinkService after the screen finished", linkService()?.foreground == true)
        assertEquals("the link was closed with the screen", 0, session.closes.get())
        assertTrue("the start did not record the wish", LinkWish(target).wanted)
        // the notification has no action (operator 2026-11-02): Stop lives in the app
        assertTrue("the app's Stop was refused", LinkService.stop(target))
        within("Stop closed the link", WAIT_S) { session.closes.get() == 1 }
        within("Stop ended the service", WAIT_S) { linkService() == null }
        assertFalse("Stop left the wish set", LinkWish(target).wanted)
    }

    @Test
    fun stickyRestart_reopensTheWantedLinkAndObeysStop() {
        LinkWish(target).wanted = true
        restart()
        within("the restart opened the wanted link", WAIT_S) { session.opens.get() == 1 }
        val dump = shell("dumpsys activity services ${target.packageName}/${LinkService::class.java.name}")
        assertTrue("not restarted after a kill (START_STICKY): $dump", "stopIfKilled=false" in dump)
        LinkService.stop(target)
        within("Stop ended the service", WAIT_S) { linkService() == null }
        restart()
        Thread.sleep(STOPPED_MS)
        assertEquals("a restart after Stop opened the link", 1, session.opens.get())
        within("a restart after Stop left the service running", WAIT_S) { linkService() == null }
    }

    @Test
    fun satPl82_anExplicitStartFromOutsideTheAppIsRefused() {
        LinkWish(target).wanted = true
        val name = "${target.packageName}/${LinkService::class.java.name}"
        val out = shell("am start-foreground-service -n $name")
        Thread.sleep(STOPPED_MS)
        assertNull("an outside start ran the service: $out", linkService())
        assertEquals("an outside start opened the link", 0, session.opens.get())
    }

    @Test
    fun satPl81_theLinkNotificationIsTheAppNameAndBatteryTextWithAnImmutableTapAndNoAction() {
        val shown = LinkService.linkNotification(target, LinkBattery.Reading(connected = true, g2 = 100))
        assertEquals(LinkChannel.ID_QUIET, shown.channelId) // the badge setting is off by default
        val name = target.applicationInfo.loadLabel(target.packageManager).toString()
        assertEquals(name, shown.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("G2: 100%", shown.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertNull("a full-screen intent", shown.fullScreenIntent)
        assertTrue("a mutable tap intent", checkNotNull(shown.contentIntent).isImmutable)
        assertEquals("an action button (operator 2026-11-02: none)", 0, shown.actions?.size ?: 0)
        assertEquals(Notification.VISIBILITY_PUBLIC, shown.visibility)
        val channel = target.getSystemService(NotificationManager::class.java).getNotificationChannel(shown.channelId)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
    }

    @Test
    fun aRefusedForegroundState_opensNothingAndStopsWithoutACrash() {
        LinkWish(target).wanted = true
        LinkSessions.refuseForeground = true
        try {
            // a plain start (no foreground promise), as the system's restart: the platform refuses startForeground
            target.startService(Intent(target, LinkService::class.java))
            Thread.sleep(STOPPED_MS)
            within("the refused service stopped", WAIT_S) { linkService() == null }
            assertEquals("a refused start opened the link", 0, session.opens.get())
            assertTrue("a refusal cleared the wish", LinkWish(target).wanted)
        } finally {
            LinkSessions.refuseForeground = false
        }
    }

    /** What the system delivers after a kill of a sticky service: a start without an action of ours. */
    private fun restart() {
        target.startForegroundService(Intent(target, LinkService::class.java))
    }

    private fun home() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        target.startActivity(home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun linkService(): ActivityManager.RunningServiceInfo? =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .firstOrNull { it.service.className == LinkService::class.java.name }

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

    /** The link stand-in: `open` sends one request the server holds (when [url] is set); it counts what happened. */
    private class HeldSession(
        private val client: OkHttpClient,
    ) : LinkSession {
        @Volatile var url: String? = null
        val opens = AtomicInteger()
        val answers = AtomicInteger()
        val closes = AtomicInteger()

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
            val get = Request.Builder().url(url ?: return).build()
            runCatching { client.newCall(get).execute().use { if (it.isSuccessful) answers.incrementAndGet() } }
        }

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private companion object {
        const val HOST = "localhost"
        const val HOLD_S = 35L
        const val ANSWER_S = 120L
        const val WAIT_S = 20L
        const val STOPPED_MS = 3_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
