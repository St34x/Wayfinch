// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.debug.proto.PrototypeActivity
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.345 fix before merge (operator 2026-11-03), api36 row: the link is ON by default after a successful phone
 * enrolment. A scripted enrolment is stored; with no tap on any switch the wish is set, `LinkService` runs the session,
 * Home shows the status word and the Settings `Link` switch shows on. Switch off -> the system's restart (a start with
 * no action of ours, as after a kill) opens nothing and the service ends; switch on -> the link starts again. The
 * planted negative (an enrolment path that does not set the wish) is run on a side branch: the first row is red.
 */
class LinkOnAfterEnrolInstrumentedTest {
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

    private class Stores : EnrolStarter {
        val attempts = AtomicInteger()
        private val stored = AtomicBoolean()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        /** False until the scripted enrolment stored: on an enrolled phone a tap only confirms a re-enrolment. */
        override fun enrolled(): Boolean = stored.get()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            attempts.incrementAndGet()
            keyShown(FINGERPRINT)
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
    private val starter = Stores()
    private val opened = mutableListOf<Activity>()

    @Before
    fun setUp() {
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = starter
        LinkSessions.testSession = session
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        LinkServiceKit.stop()
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun tree(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { tree(group.getChildAt(it)) }
    }

    private fun views(activity: Activity): List<View> {
        var all = emptyList<View>()
        instrumentation.runOnMainSync { all = tree(activity.window.decorView) }
        return all
    }

    private fun words(activity: Activity): List<String> =
        views(activity).filterIsInstance<TextView>().map { it.text.toString() }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRunning(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    private fun waitUntil(
        what: String,
        ms: Long = WAIT_MS,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + ms
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", check())
    }

    private fun settings(): Pair<Activity, Switch> {
        val intent = Intent(target, LinkSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val page = instrumentation.startActivitySync(intent).also { opened += it }
        waitUntil("the switch enabled for an enrolled phone") {
            views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }.isEnabled
        }
        return page to views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }
    }

    /** What the system delivers after a kill of a sticky service: a start without an action of ours. */
    private fun restart() {
        target.startForegroundService(Intent(target, LinkService::class.java))
    }

    private fun enrol() {
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the stored enrolment") { starter.attempts.get() == 1 }
        }
    }

    @Test
    fun aStoredEnrolment_startsTheLinkWithoutTouchingTheSwitch_offStaysOffAcrossARestart_onStartsAgain() {
        enrol()
        waitUntil("the wish set by the enrolment, no switch tap") { LinkWish(target).wanted }
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
        waitUntil("the service running the link") { serviceRunning() }
        val home = instrumentation.startActivitySync(Intent(target, PrototypeActivity::class.java).addFlags(NEW_TASK))
        opened += home
        // T1.375 (L6): the service runs the test session; Home's own link never started: stopped
        waitUntil("Home shows the status word") { "Link: stopped" in words(home) }
        val banner = views(home).filterIsInstance<TextView>().firstOrNull { it.text == "Hermes link is stopped" }
        assertEquals("the stopped warning shows with the link running", View.GONE, banner?.visibility)
        val (_, link) = settings()
        assertTrue("the Settings switch does not show on after the enrolment", link.isChecked)

        instrumentation.runOnMainSync { link.performClick() }
        waitUntil("the switch off closed the link") { session.closes.get() == 1 }
        assertFalse("the wish stayed set after off", LinkWish(target).wanted)
        waitUntil("the service ended") { !serviceRunning() }
        restart()
        Thread.sleep(SETTLE_MS)
        assertEquals("a restart after off opened the link", 1, session.opens.get())
        waitUntil("a restart after off left the service running") { !serviceRunning() }

        instrumentation.runOnMainSync { link.performClick() }
        waitUntil("the switch on started the link again") { session.opens.get() == 2 }
        assertTrue(LinkWish(target).wanted)
    }

    @Test
    fun aFailedEnrolment_leavesTheLinkOff() {
        EnrolStarter.testStarter =
            object : EnrolStarter by starter {
                override fun start(
                    parsed: EnrolmentPayload.Parsed,
                    keyShown: (String) -> Unit,
                ): EnrolResult {
                    starter.attempts.incrementAndGet()
                    return EnrolResult.Failed
                }
            }
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the failed attempt") { starter.attempts.get() == 1 }
            waitUntil("the service ended after the failed attempt") { !serviceRunning() }
        }
        assertFalse("a failed enrolment set the wish", LinkWish(target).wanted)
        assertEquals("a failed enrolment opened the link", 0, session.opens.get())
    }
}

private const val NEW_TASK = Intent.FLAG_ACTIVITY_NEW_TASK
private const val WAIT_MS = 15_000L
private const val POLL_MS = 100L
private const val SETTLE_MS = 2_000L
private const val MAX_SERVICES = 50
private const val FINGERPRINT = "T1345 0000 0000 0001"
private const val DEVICE_ID = "dev-t1345"
