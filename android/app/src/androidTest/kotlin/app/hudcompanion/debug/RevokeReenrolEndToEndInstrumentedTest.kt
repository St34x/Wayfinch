// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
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
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkSessions
import app.hudcompanion.service.LinkWish
import app.hudcompanion.service.NotificationPermissionRule
import app.hudcompanion.ui.ShellActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.371 [operator 2026-11-04], the end-to-end row in one test: enrolled and linked -> the server revokes -> the app
 * reads as not enrolled, the link service stops with the wish cleared, the open Prototype screen gives way to the
 * enrolment paste input -> a fresh link is pasted and confirmed -> enrolled again -> the link turns on by itself and a
 * NEW link is up on Home (R339-I8: no dead link kept until a restart). The enrolment and the link are scripted
 * doubles of the stores and the server (the real Keystore wipe and re-enrolment against the fake enrolment server
 * run in `:hermeslink` `RevokeReenrolInstrumentedTest`); like the real link, the double wipes before it shows
 * `REVOKED`. Planted negatives sit beside it (`RevokedLinkInstrumentedTest`, `EnrolledStoresInstrumentedTest`).
 */
class RevokeReenrolEndToEndInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private class Link : ProtoLink {
        val status = MutableStateFlow(LinkStatus())
        val starts = AtomicInteger()
        override val state = status
        override val messages: Flow<MsgOutBody> = Channel<MsgOutBody>().receiveAsFlow()
        override val refusals: Flow<LaneRefusal> = Channel<LaneRefusal>().receiveAsFlow()

        override fun start() {
            starts.incrementAndGet()
        }

        override fun stop() = Unit

        override fun send(text: String): String? = "m1"
    }

    /** The phone's identity: present until the revocation wipes it, stored again by a confirmed attempt. */
    private class Identity : EnrolStarter {
        val present = AtomicBoolean(true)
        val attempts = AtomicInteger()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = present.get()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            attempts.incrementAndGet()
            keyShown(FINGERPRINT)
            present.set(true)
            return EnrolResult.Stored(DEVICE_ID)
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
    private val opened = mutableListOf<Activity>()
    private val identity = Identity()
    private val first = Link()
    private val second = Link()
    private val links = ArrayDeque(listOf(first, second))
    private lateinit var controller: ProtoController

    @Before
    fun setUp() {
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        EnrolStarter.testStarter = identity
        LinkSessions.testSession = null
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        val linkOf = { synchronized(links) { links.firstOrNull() } }
        controller = ProtoController(linkOf, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers)
        ProtoProcess.install(controller)
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        LinkServiceKit.stop()
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        LinkWish(target).wanted = false
        scope.cancel()
    }

    private fun within(
        what: String,
        holds: () -> Boolean,
    ) {
        val end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_S)
        while (!holds()) {
            check(SystemClock.uptimeMillis() < end) { "never: $what" }
            Thread.sleep(POLL_MS)
        }
    }

    private fun tree(root: View): List<View> {
        val group = root as? ViewGroup ?: return listOf(root)
        return listOf(root) + (0 until group.childCount).flatMap { tree(group.getChildAt(it)) }
    }

    private fun words(activity: Activity): List<String> {
        var all = emptyList<String>()
        instrumentation.runOnMainSync {
            all =
                tree(activity.window.decorView)
                    .filterIsInstance<TextView>()
                    .filter { it.isShown }
                    .map { it.text.toString() }
        }
        return all
    }

    /** A finger on the screen's one button (Paste, then Enrol): a disabled button does not click. */
    private fun touch(activity: Activity) =
        instrumentation.runOnMainSync {
            val button = tree(activity.window.decorView).filterIsInstance<Button>().first { it.isShown }
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(now, now, action, button.width / 2f, button.height / 2f, 0)
                button.dispatchTouchEvent(event)
                event.recycle()
            }
        }

    private fun buttonReady(activity: Activity): Boolean {
        var ready = false
        instrumentation.runOnMainSync {
            ready = tree(activity.window.decorView).filterIsInstance<Button>().any { it.isShown && it.isEnabled }
        }
        return ready
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRuns(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    private fun home(): Activity =
        instrumentation
            .startActivitySync(Intent(target, PrototypeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            .also { opened += it }

    /** What the real link does on close 4403 / a marked 403: the identity is wiped, then `REVOKED` is shown. */
    private fun serverRevokes() {
        identity.present.set(false)
        synchronized(links) { links.removeFirst() }
        first.status.value = LinkStatus(LinkState.REVOKED)
    }

    private fun pasteAndConfirm(screen: Activity) {
        val link = ScreenKit.fragment(ScreenKit.json("https://fresh.example"))
        within("the paste input has focus") { screen.hasWindowFocus() && buttonReady(screen) }
        assertTrue("the paste input", target.getString(R.string.app_enrol_hint) in words(screen))
        instrumentation.runOnMainSync {
            screen.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("enrol", link))
        }
        touch(screen) // "Paste"
        within("Enrol at the pasted host") { ScreenKit.enrolAt("fresh.example") in words(screen) }
        within("the Enrol tap enabled") { buttonReady(screen) }
        touch(screen) // "Enrol"
        within("the stored enrolment") { identity.attempts.get() == 1 }
    }

    @Test
    fun enrolled_serverRevokes_appWipesAndShowsEnrolment_pasteAFreshLink_enrolledAgain_linkUp() {
        val enrolScreen = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        monitors += enrolScreen
        assertTrue(LinkService.startLink(target))
        within("the first link started") { first.starts.get() == 1 }
        val linked = home()
        first.status.value = LinkStatus(connected = true)
        within("Home shows the link up") { target.getString(R.string.app_link_status_up) in words(linked) }

        serverRevokes()
        val enrol = checkNotNull(enrolScreen.waitForActivityWithTimeout(LONG_MS)) { "no enrolment screen" }
        opened += enrol
        assertNull("the enrolment screen got a link", enrol.intent.data)
        within("Prototype closed") { linked.isDestroyed }
        within("the link service stopped") { !serviceRuns() }
        assertFalse("the wish survived the revocation", LinkWish(target).wanted)
        assertFalse("still enrolled after the wipe", identity.enrolled())

        pasteAndConfirm(enrol)
        within("the wish set again by the enrolment") { LinkWish(target).wanted }
        within("a new link started") { second.starts.get() == 1 }
        within("the service runs the new link") { serviceRuns() }
        assertEquals("the dead link was started again", 1, first.starts.get())
        // the user leaves the success screen as after a first enrolment: Continue -> the start screen -> Home
        val homeScreen = instrumentation.addMonitor(ShellActivity::class.java.name, null, false)
        monitors += homeScreen
        within("the success screen") { words(enrol).any { DEVICE_ID in it } && buttonReady(enrol) }
        touch(enrol) // "Continue"
        val back = checkNotNull(homeScreen.waitForActivityWithTimeout(LONG_MS)) { "Continue did not reach Home" }
        opened += back
        second.status.value = LinkStatus(connected = true)
        within("the shell's Home is shown") { back.hasWindowFocus() }
        assertFalse("the screen kept the revoked mark (R339-I8)", controller.revoked)
        assertTrue("sending is open again", controller.canSend("hello"))
    }

    /** Review I3 (T1.383a r2): the same revocation while the SHELL's Home is in front opens enrolment and closes it. */
    @Test
    fun onTheShellHome_serverRevokes_enrolmentOpensAndTheShellCloses() {
        val enrolScreen = instrumentation.addMonitor(EnrollActivity::class.java.name, null, false)
        monitors += enrolScreen
        assertTrue(LinkService.startLink(target))
        within("the first link started") { first.starts.get() == 1 }
        val shell =
            instrumentation
                .startActivitySync(Intent(target, ShellActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                .also { opened += it }
        first.status.value = LinkStatus(connected = true)
        within("the shell's Home is shown") { shell.hasWindowFocus() }

        serverRevokes()
        val enrol = checkNotNull(enrolScreen.waitForActivityWithTimeout(LONG_MS)) { "no enrolment from the shell" }
        opened += enrol
        assertNull("the enrolment screen got a link", enrol.intent.data)
        within("the shell closed") { shell.isDestroyed }
        within("the link service stopped") { !serviceRuns() }
    }

    private companion object {
        const val WAIT_S = 20L
        const val POLL_MS = 100L
        const val LONG_MS = 10_000L
        const val MAX_SERVICES = 50
        const val DEVICE_ID = "dev-reenrolled"
        const val FINGERPRINT = "AB12 CD34"
    }
}
