// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.Switch
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.debug.proto.PrototypeActivity
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.345 on a device (operator 2026-11-03): Home (the Prototype screen of this build) has the read-only status line and
 * the stopped warning but no switch and no Start button, and a tap on the warning opens Settings -> Link, which has the
 * `Link` switch; the switch on starts the link, off closes it and clears the wish. The warning-only and no-switch rows
 * are red when a switch or a Start button is added to Home (scratch plants, run on a side branch).
 */
class LinkSwitchPlacementInstrumentedTest {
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

    private class Enrolled : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = true

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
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
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = Enrolled()
        LinkSessions.testSession = session
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(Link(), ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        instrumentation.uiAutomation.executeShellCommand("cmd appops reset ${target.packageName}").close()
        LinkServiceKit.stop()
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun home(): PrototypeActivity {
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return (instrumentation.startActivitySync(intent) as PrototypeActivity).also { opened += it }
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

    private fun text(
        activity: Activity,
        shown: String,
    ): TextView? = views(activity).filterIsInstance<TextView>().firstOrNull { it.text.toString() == shown }

    private fun waitUntil(
        what: String,
        ms: Long = WAIT_MS,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + ms
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", check())
    }

    @Test
    fun home_hasTheStatusLineAndTheWarningButNoSwitchAndNoStartButton() {
        val screen = home()
        val all = views(screen)
        assertEquals("a switch or check box on Home", emptyList<View>(), all.filterIsInstance<CompoundButton>())
        val buttons = all.filterIsInstance<Button>().map { it.text.toString() }
        assertTrue("a Start button on Home: $buttons", buttons.none { it.contains("start", ignoreCase = true) })
        val words = all.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("no status line: $words", "Link: off" in words)
        assertTrue("a Start text on Home: $words", words.none { it.startsWith("Start", ignoreCase = true) })
        val banner = checkNotNull(text(screen, "Hermes link is stopped")) { "no stopped warning: $words" }
        assertEquals(View.VISIBLE, banner.visibility)
        assertFalse("the warning is a button", banner is Button)
        assertFalse("the warning has children", (banner as View) is ViewGroup)
    }

    @Test
    fun home_withTheLinkWanted_showsTheWordAndNoWarning() {
        LinkWish(target).wanted = true
        val screen = home()
        // T1.375 (L6): the wish alone starts nothing; Home's link never started, so it says stopped
        waitUntil("the status word") { text(screen, "Link: stopped") != null }
        val banner = text(screen, "Hermes link is stopped")
        assertNotNull(banner)
        assertEquals("the warning shows with the link wanted", View.GONE, banner?.visibility)
        assertTrue(views(screen).none { it is CompoundButton })
    }

    @Test
    fun home_withTheNotificationDenied_showsOneLineThatOpensTheAppNotificationSettings() {
        LinkWish(target).wanted = true
        instrumentation.uiAutomation
            .executeShellCommand(
                "cmd appops set ${target.packageName} POST_NOTIFICATION ignore",
            ).close()
        val screen = home()
        val line = "The notification is hidden; allow it in the app settings"
        waitUntil("the hidden-notification line") { text(screen, line)?.visibility == View.VISIBLE }
        assertFalse(target.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        assertFalse("the line is a button", text(screen, line) is Button)
    }

    @Test
    fun tappingTheWarning_opensSettingsLinkWhereTheSwitchIs() {
        val settings =
            instrumentation.addMonitor(LinkSettingsActivity::class.java.name, null, false).also {
                monitors +=
                    it
            }
        val screen = home()
        val banner = checkNotNull(text(screen, "Hermes link is stopped"))
        instrumentation.runOnMainSync { banner.performClick() }
        val page =
            checkNotNull(settings.waitForActivityWithTimeout(WAIT_MS)) { "the warning did not open Settings -> Link" }
        opened += page
        val switches = views(page).filterIsInstance<Switch>()
        // T1.371: the page also holds the "Allow screenshots" switch, which never touches the link; T1.346 added the
        // "Reconnect after a restart or update" switch between the two
        val names = switches.map { it.text.toString() }
        val want = listOf("Link", "Reconnect after a restart or update", "Allow screenshots")
        assertEquals("the Link switch is on the Settings page", want, names)
        assertEquals("tapping the warning started the link", 0, session.opens.get())
    }

    @Test
    fun theSwitchOn_startsTheLink_andOffClosesItAndClearsTheWish() {
        val intent = Intent(target, LinkSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val page = instrumentation.startActivitySync(intent).also { opened += it }
        waitUntil(
            "the switch enabled for an enrolled phone",
        ) { views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }.isEnabled }
        val link = views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }
        assertFalse(link.isChecked)
        instrumentation.runOnMainSync { link.performClick() }
        waitUntil("the session opened by the switch") { session.opens.get() == 1 }
        assertTrue("the wish was not set", LinkWish(target).wanted)
        instrumentation.runOnMainSync { link.performClick() }
        waitUntil("the switch off closed the link") { session.closes.get() == 1 }
        assertFalse("the wish stayed set", LinkWish(target).wanted)
    }
}

private const val WAIT_MS = 10_000L
private const val POLL_MS = 100L
