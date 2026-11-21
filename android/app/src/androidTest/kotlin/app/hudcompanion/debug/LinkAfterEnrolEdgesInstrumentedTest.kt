// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Edges of the always-on link after a phone enrolment (api36 rows): a stored enrolment survives as a wish on disk and
 * reopens the link from a restart without any switch; an enrolment that did not store never turns it on, and never
 * closes a link that already runs; a switch turned off is not turned on again by the enrolment screen being recreated
 * or opened again; a hidden notification does not stop the service; Home never offers a way to start the link.
 */
class LinkAfterEnrolEdgesInstrumentedTest {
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

    /** One scripted enrolment: [answer] is what the attempt ends with; [known] is what the phone says about itself. */
    private class Starter(
        val answer: () -> EnrolResult,
        val known: () -> Boolean = { false },
    ) : EnrolStarter {
        val attempts = AtomicInteger()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = known()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            attempts.incrementAndGet()
            keyShown(FINGERPRINT)
            return answer()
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
    private val opened = mutableListOf<Activity>()

    @Before
    fun setUp() {
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        instrumentation.uiAutomation.executeShellCommand("cmd appops reset ${target.packageName}").close()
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

    private fun home(): Activity {
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return instrumentation.startActivitySync(intent).also { opened += it }
    }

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
        assertTrue("timed out: $what", check())
    }

    /** The enrolment screen for a fresh link, scripted with [starter]; [body] runs while it is open. */
    private fun withScreen(
        starter: Starter,
        body: (ActivityScenario<EnrollActivity>) -> Unit,
    ) {
        EnrolStarter.testStarter = starter
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            body(screen)
        }
    }

    private fun enrolStored(): Starter {
        val stored = AtomicBoolean()
        val starter = Starter({ EnrolResult.Stored(DEVICE_ID).also { stored.set(true) } }, { stored.get() })
        withScreen(starter) { waitUntil("the stored enrolment") { starter.attempts.get() == 1 } }
        return starter
    }

    @Test
    fun aStoredEnrolment_leavesTheWishOnDisk_andAnyRestartReopensTheLinkWithoutTheSwitch() {
        enrolStored()
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
        val file = File(target.dataDir, "shared_prefs/link_service.xml")
        waitUntil("the wish written to disk") {
            file.exists() && file.readText().contains("name=\"wanted\" value=\"true\"")
        }

        target.stopService(Intent(target, LinkService::class.java)) // the service is gone, the wish is not
        waitUntil("the service ended") { running() == null }
        assertTrue("the wish was cleared with the service", LinkWish(target).wanted)
        // the system's restart: a start with no action of ours
        target.startForegroundService(Intent(target, LinkService::class.java))
        waitUntil("the restart reopened the link") { session.opens.get() == 2 }
        waitUntil("the restarted service is in the foreground") { running()?.foreground == true }
    }

    @Test
    fun anEnrolmentThatDidNotStore_leavesTheLinkOff_forEveryEndOtherThanSuccess() {
        val ends: List<() -> EnrolResult> =
            listOf({ EnrolResult.NotUsable }, { EnrolResult.AskNewLink }, { error("the starter threw") })
        ends.forEach { answer ->
            val starter = Starter(answer)
            withScreen(starter) { waitUntil("the attempt") { starter.attempts.get() == 1 } }
            waitUntil("the service ended") { running() == null }
            assertFalse("an enrolment that did not store set the wish", LinkWish(target).wanted)
        }
        assertEquals("an enrolment that did not store opened the link", 0, session.opens.get())
    }

    @Test
    fun aFailedReEnrolment_keepsTheRunningLinkAndTheWish() {
        assertTrue(LinkService.startLink(target))
        waitUntil("the link running") { session.opens.get() == 1 && running()?.foreground == true }
        val starter = Starter({ EnrolResult.Failed }, { true })
        EnrolStarter.testStarter = starter
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            val before = ScreenKit.shown(screen)
            ScreenKit.touch(screen) // the confirm of a re-enrolment
            ScreenKit.eventually("the re-enrolment confirm") { ScreenKit.shown(screen) != before }
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the failed attempt") { starter.attempts.get() == 1 }
            Thread.sleep(SETTLE_MS)
        }
        assertTrue("a failed re-enrolment cleared the wish", LinkWish(target).wanted)
        assertEquals("a failed re-enrolment closed the link", 0, session.closes.get())
        assertEquals("a failed re-enrolment opened a second link", 1, session.opens.get())
        assertNotNull("the service ended with the link wanted", running())
    }

    @Test
    fun aSwitchOffAfterAnEnrolment_isNotUndoneByTheScreenBeingRecreatedOrOpenedAgain() {
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        val stored = AtomicBoolean()
        val starter = Starter({ EnrolResult.Stored(DEVICE_ID).also { stored.set(true) } }, { stored.get() })
        EnrolStarter.testStarter = starter
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the link opened by the enrolment") { session.opens.get() == 1 && running() != null }

            LinkService.stop(target) // the Settings switch, off
            waitUntil("the link closed") { session.closes.get() == 1 && running() == null }
            screen.recreate()
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { again -> again.recreate() }
            Thread.sleep(SETTLE_MS)
        }
        Thread.sleep(SETTLE_MS)
        assertFalse("a redraw of the enrolment screen turned the wish on", LinkWish(target).wanted)
        assertEquals("a redraw of the enrolment screen opened the link", 1, session.opens.get())
        assertEquals("a redraw of the enrolment screen started another attempt", 1, starter.attempts.get())
        assertEquals("the service runs for nothing", null, running())
    }

    @Test
    fun aHiddenNotification_doesNotStopTheLinkServiceStartedByAnEnrolment() {
        val hide = "cmd appops set ${target.packageName} POST_NOTIFICATION ignore"
        instrumentation.uiAutomation.executeShellCommand(hide).close()
        assertFalse(target.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        enrolStored()
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
        waitUntil("the service in the foreground") { running()?.foreground == true }
        Thread.sleep(SETTLE_MS)
        assertNotNull("the service ended with the notification hidden", running())
        assertEquals("the link was closed", 0, session.closes.get())
        assertTrue(LinkWish(target).wanted)
        val screen = home()
        val line = "The notification is hidden; allow it in the app settings"
        waitUntil("the hidden-notification line") {
            views(screen).filterIsInstance<TextView>().any { it.text == line && it.visibility == View.VISIBLE }
        }
    }

    @Test
    fun home_afterTheLinkWentOff_hasNoStartAndATapOnTheWarningStartsNothing() {
        enrolStored()
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
        LinkService.stop(target)
        waitUntil("the link closed") { session.closes.get() == 1 && running() == null }
        val screen = home()
        val all = views(screen)
        val texts = all.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("Home shows no stopped word: $texts", "Link: off" in texts)
        assertTrue("a Start control on Home: $texts", texts.none { it.contains("start", ignoreCase = true) })
        val startButtons = all.filterIsInstance<Button>().filter { it.text.contains("Start") }
        assertTrue("a button on Home starts the link: $startButtons", startButtons.isEmpty())
        val banner = all.filterIsInstance<TextView>().first { it.text == "Hermes link is stopped" }
        instrumentation.runOnMainSync { banner.performClick() }
        Thread.sleep(SETTLE_MS)
        assertFalse("the warning turned the wish on", LinkWish(target).wanted)
        assertEquals("the warning opened the link", 1, session.opens.get())
    }
}

private const val WAIT_MS = 15_000L
private const val POLL_MS = 100L
private const val SETTLE_MS = 2_000L
private const val MAX_SERVICES = 50
private const val FINGERPRINT = "QA00 0000 0000 0001"
private const val DEVICE_ID = "dev-qa-link"
