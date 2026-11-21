// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.enroll.EnrollActivity
import app.hudcompanion.enroll.ScreenKit
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkSession
import app.hudcompanion.service.LinkSessions
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.NotificationPermissionRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.345 api36 row for the main path: the operator answers the signer card in another app, so the enrolment result
 * arrives while this app is in the background (Home pressed, the enrol screen stopped, no visible screen). The scripted
 * attempt blocks; the test sends the Home key, waits until the screen is stopped, then releases it with a stored
 * enrolment. `LinkService` then changes its notification from the wait to the link by a second `startForeground`: the
 * service must still be foreground with the link open (not closed, not stopped) and the wish set. A refused
 * foreground state would close the session and end the service (the planted negative sets the test hook that refuses).
 */
class LinkAfterEnrolBackgroundInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private class Link : ProtoLink {
        override val state: StateFlow<LinkStatus> = MutableStateFlow(LinkStatus())
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() = Unit

        override fun stop() = Unit

        override fun send(text: String): String? = null
    }

    /** An enrolment that waits for the test, then stores: the answer of the signer card. */
    private class Waits : EnrolStarter {
        val attempts = AtomicInteger()
        val answer = CountDownLatch(1)
        private val stored = AtomicBoolean()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = stored.get()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            attempts.incrementAndGet()
            keyShown(FINGERPRINT)
            check(answer.await(ANSWER_S, TimeUnit.SECONDS)) { "the test never answered" }
            return EnrolResult.Stored(DEVICE_ID).also { stored.set(true) }
        }
    }

    private class Session : LinkSession {
        val opens = AtomicInteger()
        val closes = AtomicInteger()

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
        }

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val session = Session()
    private val waits = Waits()
    private val stopped = AtomicBoolean()
    private val resumedAfterStop = AtomicInteger()

    /** Notes when the enrol screen is stopped (Home) and whether it ever comes back to the front after that. */
    private val screens =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(
                activity: Activity,
                savedInstanceState: Bundle?,
            ) = Unit

            override fun onActivityStarted(activity: Activity) = Unit

            override fun onActivityResumed(activity: Activity) {
                if (activity is EnrollActivity && stopped.get()) resumedAfterStop.incrementAndGet()
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                if (activity is EnrollActivity) stopped.set(true)
            }

            override fun onActivitySaveInstanceState(
                activity: Activity,
                outState: Bundle,
            ) = Unit

            override fun onActivityDestroyed(activity: Activity) = Unit
        }

    @Before
    fun setUp() {
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = waits
        LinkSessions.testSession = session
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
        (target.applicationContext as Application).registerActivityLifecycleCallbacks(screens)
    }

    @After
    fun tearDown() {
        waits.answer.countDown()
        (target.applicationContext as Application).unregisterActivityLifecycleCallbacks(screens)
        LinkServiceKit.stop()
        LinkSessions.testSession = null
        LinkSessions.refuseForeground = false
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor
            .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader()
            .use { it.readText() }

    private fun running(): ActivityManager.RunningServiceInfo? =
        @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .firstOrNull { it.service.className == LinkService::class.java.name }

    private fun waitUntil(
        what: String,
        ms: Long = WAIT_MS,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + ms
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        if (!check()) fail("timed out: $what\n${evidence()}")
    }

    /** What the platform says: process importance, this service's record and the log lines about foreground state. */
    private fun evidence(): String {
        val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        val record = "${target.packageName}/${LinkService::class.java.name}"
        val service =
            shell("dumpsys activity services $record")
                .lines()
                .filter { line -> SERVICE_WORDS.any { line.contains(it, ignoreCase = true) } }
                .joinToString("\n") { "  ${it.trim()}" }
        val log =
            shell("logcat -d -v time")
                .lines()
                .filter { line -> "Looper" !in line && LOG_WORDS.any { line.contains(it, ignoreCase = true) } }
                .takeLast(LOG_LINES)
                .joinToString("\n") { "  ${it.take(LOG_WIDTH)}" }
        val state =
            listOf(
                "importance=${me.importance} (100 foreground, 125 foreground service, 400 background)",
                "stopped=${stopped.get()} resumedAfterStop=${resumedAfterStop.get()}",
                "opens=${session.opens.get()} closes=${session.closes.get()} wish=${LinkWish(target).wanted}",
                "running=${running()?.let { "foreground=${it.foreground}" }}",
            ).joinToString(" ")
        return "$state\nservice record:\n$service\nlog:\n$log"
    }

    @Test
    fun aStoredEnrolment_thatArrivesWithTheAppInTheBackground_keepsTheServiceForegroundAndTheLinkOn() {
        shell("logcat -c")
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the attempt waits for the signer") { waits.attempts.get() == 1 }
            waitUntil("the wait held in the foreground") { running()?.foreground == true }
            assertEquals("the link opened before the answer", 0, session.opens.get())

            shell("input keyevent KEYCODE_HOME")
            waitUntil("the enrol screen stopped by Home") { stopped.get() }
            Thread.sleep(SETTLE_MS)
            assertEquals("the enrol screen came back to the front", 0, resumedAfterStop.get())

            waits.answer.countDown() // the answer arrives; no screen of this app is in the front
            waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
            Thread.sleep(SETTLE_MS) // a refusal of the foreground state closes the link and ends the service
            val after = evidence()
            assertEquals("the app was in the front again: $after", 0, resumedAfterStop.get())
            assertTrue("the wish is not on: $after", LinkWish(target).wanted)
            assertEquals("the link was closed: $after", 0, session.closes.get())
            assertEquals("the link was opened twice: $after", 1, session.opens.get())
            assertNotNull("the service ended: $after", running())
            assertTrue("the service is not foreground: $after", running()?.foreground == true)
            assertTrue("a refused foreground start in the log: $after", REFUSED !in after)
        }
    }
}

private const val ANSWER_S = 60L
private const val WAIT_MS = 15_000L
private const val POLL_MS = 100L
private const val SETTLE_MS = 2_000L
private const val MAX_SERVICES = 50
private const val LOG_LINES = 40
private const val REFUSED = "ForegroundServiceStartNotAllowedException"
private const val FINGERPRINT = "T1345 0000 0000 0002"
private const val DEVICE_ID = "dev-t1345-bg"
private val SERVICE_WORDS =
    listOf("isForeground", "foregroundId", "foregroundNoti", "startForeground", "fgs", "ServiceRecord")
private const val LOG_WIDTH = 700
private val LOG_WORDS = listOf("FGS", "ForegroundService", "startForeground", "Lifecycle status change")
