// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.Button
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.hudcompanion.debug.LinkSettingsActivity
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkSession
import app.hudcompanion.service.LinkSessions
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.NotificationPermissionRule
import app.hudcompanion.shell.ScreenCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * T1.373 (interim, until the shell has a Settings tab) on a device: Home, the Prototype screen of this build, has a
 * "Settings" button in every link state of an enrolled phone: link up, link wanted but stopped, link off (the stopped
 * banner shows), and after a conversation too long for the screen. The button is in a fixed row under the scrolling
 * column (never inside a scroll view), at least 48 dp high, at least 8 dp under the scrolling part, 16 dp from the
 * screen edges and fully on screen without scrolling; a tap opens the Settings page (the Link switch is there) and
 * Back returns to Home. Each state is captured as a PNG in logcat (`System.out`, prefix [SHOT_TAG]) for the task's
 * evidence. Planted negatives: Home hides the button while the link is up ([theButtonIsThereWithTheLinkUp] goes red);
 * the button back inside the scrolling column ([theButtonStaysOnScreenAfterALongConversation] goes red).
 */
class SettingsButtonInstrumentedTest {
    /**
     * The Settings page asks for the notification permission once when it opens with the link wanted; without this
     * rule the system dialog stays on top, takes Back and the focus, and blocks the next row's launch.
     */
    @get:Rule
    val notifications = NotificationPermissionRule()

    private class Link(
        initial: LinkStatus,
    ) : ProtoLink {
        val inbound = Channel<MsgOutBody>(Channel.UNLIMITED)
        override val state: StateFlow<LinkStatus> = MutableStateFlow(initial)
        override val messages: Flow<MsgOutBody> = inbound.receiveAsFlow()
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

    private object NoSession : LinkSession {
        override fun open(ended: () -> Unit) = Unit

        override fun close() = Unit
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val density = target.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val opened = mutableListOf<Activity>()
    private var link = Link(LinkStatus())

    @Before
    fun setUp() {
        ScreenCapture.setAllowed(target, true) // evidence only: the screens apply FLAG_SECURE otherwise
        EnrolStarter.testStarter = Enrolled()
    }

    @After
    fun tearDown() {
        opened.forEach { open -> instrumentation.runOnMainSync { open.finish() } }
        LinkServiceKit.stop()
        LinkSessions.testSession = null
        EnrolStarter.testStarter = null
        LinkWish(target).wanted = false
        ScreenCapture.setAllowed(target, false)
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun home(
        wanted: Boolean,
        status: LinkStatus,
        running: Boolean = false,
    ): PrototypeActivity {
        LinkWish(target).wanted = wanted
        LinkSessions.testSession = if (running) null else NoSession // running: the service opens the controller
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        link = Link(status)
        ProtoProcess.install(ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
        if (running) assertTrue("the platform refused the link start", LinkService.startLink(target))
        val intent = Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return (instrumentation.startActivitySync(intent) as PrototypeActivity).also { opened += it }
    }

    private fun views(activity: Activity): List<View> {
        val all = mutableListOf<View>()

        fun walk(view: View) {
            all += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        instrumentation.runOnMainSync { walk(activity.window.decorView) }
        return all
    }

    private fun waitUntil(
        what: String,
        budgetMs: Long = WAIT_MS,
        detail: () -> String = { "" },
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + budgetMs
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        val done = check()
        assertTrue("timed out: $what" + if (done) "" else " ${detail()}", done)
    }

    /** The activities in the RESUMED stage now, read on the main thread as the lifecycle monitor requires. */
    private fun resumedNow(): List<Activity> {
        var found = emptyList<Activity>()
        instrumentation.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList()
        }
        return found
    }

    private fun focused(activity: Activity): Boolean {
        var focus = false
        instrumentation.runOnMainSync { focus = activity.hasWindowFocus() }
        return focus
    }

    /** The page is resumed, focused and not finishing: a Back key sent now would still have to be handled by it. */
    private fun stillUp(page: Activity): Boolean = !page.isFinishing && page in resumedNow() && focused(page)

    private fun shell(command: String): String =
        ParcelFileDescriptor
            .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader()
            .use { it.readText() }

    /**
     * Where the screen is when a wait ends: the resumed activities and window focus as the test sees them, and the
     * system's own top resumed activity and focused window (`dumpsys`), so a slow phone, a system dialog on top and
     * a lost key read differently in the failure message.
     */
    private fun whereWeAre(
        home: Activity,
        page: Activity,
    ): String {
        val dumps = listOf("activity activities" to "ResumedActivity", "window" to "mCurrentFocus")
        val system =
            dumps.joinToString(" ") { (dump, key) ->
                shell("dumpsys $dump").lineSequence().filter { key in it }.joinToString("; ") { it.trim() }
            }
        val resumed = resumedNow().map { it.javaClass.simpleName }
        return "[resumed=$resumed, home focus=${focused(home)}, settings focus=${focused(page)}, " +
            "settings finishing=${page.isFinishing}; system: $system]"
    }

    /**
     * The Back key from the Settings page, then Home resumed (an event of the lifecycle monitor, not a pause) and
     * focused. A loaded phone can take far longer than a quiet one to switch windows, so the budget is [BACK_WAIT_MS];
     * if the page is still up, focused and not finishing after [BACK_RETRY_MS] the key was lost, and it is sent once
     * more (never while the page is finishing: that second key would land on Home).
     */
    private fun backToHome(
        home: Activity,
        page: Activity,
    ) {
        val homeResumed = CountDownLatch(1)
        val watch =
            ActivityLifecycleCallback { activity, stage ->
                if (activity === home && stage == Stage.RESUMED) homeResumed.countDown()
            }
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(watch)
        try {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) // the Back key, as the person presses it
            var back = homeResumed.await(BACK_RETRY_MS, TimeUnit.MILLISECONDS)
            if (!back && stillUp(page)) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            back = back || homeResumed.await(BACK_WAIT_MS - BACK_RETRY_MS, TimeUnit.MILLISECONDS)
            if (!back) fail("timed out: Back from Settings to Home: Home not resumed ${whereWeAre(home, page)}")
            waitUntil("Back from Settings to Home: Home has no window focus", detail = { whereWeAre(home, page) }) {
                page.isFinishing && focused(home)
            }
        } finally {
            ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(watch)
        }
    }

    private fun button(
        screen: Activity,
        label: String,
    ): Button? = views(screen).filterIsInstance<Button>().firstOrNull { it.text.toString() == label }

    /**
     * The look rules of the task, checked without scrolling: fully on screen, in a fixed row (no scroll view above
     * it), >= 48 dp tall and wide, >= 8 dp under the scrolling part, 16 dp from the left, right and bottom edge.
     */
    private fun assertSettingsButtonLooksRight(screen: Activity) {
        val settings = checkNotNull(button(screen, "Settings")) { "Home has no Settings button" }
        val seen = Rect()
        var whole = false
        var inScroll = true
        instrumentation.runOnMainSync {
            whole = settings.getGlobalVisibleRect(seen) && seen.height() == settings.height
            inScroll = generateSequence<ViewParent>(settings.parent) { it.parent }.any { it is ScrollView }
        }
        assertTrue("the Settings button is cut off or hidden: $seen", whole && settings.visibility == View.VISIBLE)
        assertFalse("the Settings button sits inside a scroll view: a long conversation pushes it away", inScroll)
        assertTrue("shorter than 48 dp: ${settings.height} px", settings.height >= MIN_DP * density)
        assertTrue("narrower than 48 dp: ${settings.width} px", settings.width >= MIN_DP * density)
        val row = settings.parent as ViewGroup
        val scroll = views(screen).filterIsInstance<ScrollView>().first()
        assertTrue("less than 8 dp under the scrolling part", settings.top - scroll.bottom >= GAP_DP * density)
        assertTrue("less than 16 dp from the left edge", settings.left - row.paddingLeft >= MARGIN_DP * density)
        val rightGap = row.width - row.paddingRight - settings.right
        assertTrue("less than 16 dp from the right edge", rightGap >= MARGIN_DP * density)
        val bottomGap = row.height - row.paddingBottom - settings.bottom
        assertTrue("less than 16 dp from the bottom", bottomGap >= MARGIN_DP * density)
    }

    /** Settings is on Home in this state, a tap opens the page with the Link switch, Back returns to Home. */
    private fun assertOpensSettingsAndBackReturns(
        screen: PrototypeActivity,
        shot: String,
    ) {
        assertSettingsButtonLooksRight(screen)
        shoot("home-$shot")
        val monitor = instrumentation.addMonitor(LinkSettingsActivity::class.java.name, null, false)
        try {
            val settings = checkNotNull(button(screen, "Settings"))
            instrumentation.runOnMainSync { settings.performClick() }
            val page = checkNotNull(monitor.waitForActivityWithTimeout(WAIT_MS)) { "the button did not open Settings" }
            opened += page
            waitUntil("the Link switch on the Settings page") {
                views(page).filterIsInstance<Switch>().any { it.text.toString() == "Link" }
            }
            shoot("settings-$shot")
            backToHome(screen, page)
            assertNotNull("Home lost its Settings button after Back", button(screen, "Settings"))
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun waitForWord(
        screen: Activity,
        word: String,
    ) = waitUntil("Home reads $word") {
        views(screen).filterIsInstance<TextView>().any { it.text.toString() == word }
    }

    @Test
    fun theButtonIsThereWithTheLinkUp() {
        val screen = home(wanted = true, status = LinkStatus(connected = true, started = true), running = true)
        waitForWord(screen, "Link: up")
        assertOpensSettingsAndBackReturns(screen, "link-on")
        assertEquals("Settings asks for notifications once with the link on", 1, notifications.fake.asks.get())
    }

    @Test
    fun theButtonIsThereWithTheLinkWantedButStopped() {
        val screen = home(wanted = true, status = LinkStatus())
        waitForWord(screen, "Link: stopped")
        assertOpensSettingsAndBackReturns(screen, "link-stopped")
        assertEquals("Settings asks for notifications once with the link wanted", 1, notifications.fake.asks.get())
    }

    @Test
    fun theButtonIsThereWithTheLinkOffAndTheStoppedBannerShown() {
        val screen = home(wanted = false, status = LinkStatus())
        waitForWord(screen, "Link: off")
        waitUntil("the stopped banner") {
            views(screen).filterIsInstance<TextView>().any {
                it.text.toString() == "Hermes link is stopped" && it.visibility == View.VISIBLE
            }
        }
        assertOpensSettingsAndBackReturns(screen, "link-off")
        assertEquals("no ask with the link off", 0, notifications.fake.asks.get())
    }

    /**
     * The operator's complaint: after a long conversation the button was a scroll away. 60 answers (the screen keeps
     * 50) overflow any phone; the history is scrolled to its newest row, and the button is still whole on screen
     * with no scrolling, then opens Settings.
     */
    @Test
    fun theButtonStaysOnScreenAfterALongConversation() {
        val screen = home(wanted = true, status = LinkStatus(connected = true, started = true), running = true)
        waitForWord(screen, "Link: up")
        val last = answer(LONG_HISTORY).text
        (1..LONG_HISTORY).forEach { link.inbound.trySend(answer(it)) }
        waitUntil("the newest answer on Home") {
            views(screen).filterIsInstance<TextView>().any { it.text.toString() == last }
        }
        val scroll = views(screen).filterIsInstance<ScrollView>().first()
        waitUntil("the history scrolled to its newest row") { scroll.scrollY > 0 }
        var overflows = false
        instrumentation.runOnMainSync { overflows = scroll.canScrollVertically(-1) }
        assertTrue("the conversation does not overflow the screen: nothing to prove", overflows)
        assertOpensSettingsAndBackReturns(screen, "link-on-long-history")
        assertEquals("Settings asks for notifications once with the link on", 1, notifications.fake.asks.get())
    }

    private fun answer(n: Int) = MsgOutBody(MsgOutKind.ANSWER, "long answer %02d".format(n), "chat", true)

    /** The screen as base64 PNG lines in logcat (the runner returns no files), for the task's evidence. */
    private fun shoot(name: String) {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(QUIET_MS, WAIT_MS) // drawn and settled, not a fixed pause
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "no screenshot" }
        var bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        if (bytes.size() > MAX_SHOT_BYTES) { // a long list of rows: logcat drops the tail of a big image, so halve it
            val half = Bitmap.createScaledBitmap(shot, shot.width / 2, shot.height / 2, true)
            bytes = ByteArrayOutputStream().also { half.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }
        val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        text.chunked(CHUNK).forEachIndexed { i, part -> println("$SHOT_TAG $name $i $part") }
        println("$SHOT_TAG $name end ${text.length}")
    }

    private companion object {
        const val SHOT_TAG = "T1373SHOT"
        const val CHUNK = 3000
        const val PNG_QUALITY = 100
        const val MAX_SHOT_BYTES = 150_000
        const val MIN_DP = 48
        const val GAP_DP = 8
        const val MARGIN_DP = 16
        const val LONG_HISTORY = 60
        const val WAIT_MS = 10_000L
        const val BACK_WAIT_MS = 20_000L // Home after Back: a phone under load switches windows slowly
        const val BACK_RETRY_MS = 6_000L // the page still up and focused by then: the Back key was lost
        const val POLL_MS = 100L
        const val QUIET_MS = 500L
    }
}
