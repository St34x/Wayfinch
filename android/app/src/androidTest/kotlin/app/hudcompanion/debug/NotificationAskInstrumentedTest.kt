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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.345 (operator 2026-11-04) on a device: the notification permission is asked on the enrolment success screen, right
 * after the link turned itself on; when it is not held after that, the Settings -> Link page asks once when it opens
 * with the link on; a held permission is never asked for; the link runs whatever the answer. The system's permission
 * is a counting stand-in here ([NotificationPermissionRule]), so no row raises the real dialog or leaves one behind.
 */
class NotificationAskInstrumentedTest {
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

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
        }

        override fun close() = Unit
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val session = Session()
    private val starter = Stores()
    private val opened = mutableListOf<Activity>()
    private val fake get() = notifications.fake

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

    private fun waitUntil(
        what: String,
        check: () -> Boolean,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while (!check() && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", check())
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRunning(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    /** Enrols through the success screen, runs [onSuccess] while it is shown, and leaves the screen. */
    private fun enrol(onSuccess: (ActivityScenario<EnrollActivity>) -> Unit = {}) {
        val link = ScreenKit.fragment(ScreenKit.json("https://localhost:1"))
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
            ScreenKit.awaitReady(screen)
            ScreenKit.touch(screen)
            waitUntil("the stored enrolment") { starter.attempts.get() == 1 }
            waitUntil("the success screen") { ScreenKit.shown(screen).any { DEVICE_ID in it } }
            onSuccess(screen)
        }
    }

    private fun settings(): Pair<Activity, Switch> {
        val intent = Intent(target, LinkSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val page = instrumentation.startActivitySync(intent).also { opened += it }
        waitUntil("the switch enabled for an enrolled phone") {
            views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }.isEnabled
        }
        return page to views(page).filterIsInstance<Switch>().single { it.text.toString() == "Link" }
    }

    private fun closePage(page: Activity) {
        instrumentation.runOnMainSync { page.finish() }
        opened -= page
        waitUntil("the page closed") { page.isDestroyed }
    }

    @Test
    fun enrolSuccess_missingPermission_asksOnTheSuccessScreenOnce_thenSettingsAsksOnceMore_andTheLinkRuns() {
        enrol { screen ->
            waitUntil("the ask on the success screen") { fake.asks.get() == 1 }
            screen.recreate() // a recreated success screen does not ask again
            ScreenKit.shown(screen) // (waits for the new screen to be attached)
            Thread.sleep(SETTLE_MS)
            assertEquals("the success screen asked again after a recreate", 1, fake.asks.get())
        }
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 && LinkWish(target).wanted }
        waitUntil("the service running the link") { serviceRunning() }
        assertEquals("a refusal there must not change the link", 1, session.opens.get())

        val (page, link) = settings()
        waitUntil("the fallback ask on the Settings page") { fake.asks.get() == 2 }
        assertTrue("the switch is not on", link.isChecked)
        closePage(page)
        val (again, _) = settings()
        Thread.sleep(SETTLE_MS)
        assertEquals("the Settings page asked a second time", 2, fake.asks.get())
        closePage(again)
        assertTrue("the denied link does not run", LinkWish(target).wanted && serviceRunning())
    }

    @Test
    fun enrolSuccess_deniedPermission_homeShowsTheExistingHiddenLine_andNothingAsksAgain() {
        enrol { waitUntil("the ask on the success screen") { fake.asks.get() == 1 } }
        instrumentation.uiAutomation
            .executeShellCommand("cmd appops set ${target.packageName} POST_NOTIFICATION ignore")
            .close()
        val home = instrumentation.startActivitySync(Intent(target, PrototypeActivity::class.java).addFlags(NEW_TASK))
        opened += home
        val line = "The notification is hidden; allow it in the app settings"
        waitUntil("Home's hidden-notification line") {
            views(home).filterIsInstance<TextView>().any { it.text.toString() == line && it.visibility == View.VISIBLE }
        }
        assertEquals("Home asked for the permission", 1, fake.asks.get())
    }

    @Test
    fun enrolSuccess_permissionHeld_asksNowhere() {
        fake.held = true
        enrol()
        waitUntil("the link opened by the enrolment") { session.opens.get() == 1 }
        val (page, _) = settings()
        Thread.sleep(SETTLE_MS)
        closePage(page)
        assertEquals("a held permission was asked for", 0, fake.asks.get())
        assertTrue("the held-permission ask flag was used up", !LinkWish(target).notificationAsked)
    }

    @Test
    fun allowedOnTheSuccessScreen_settingsDoesNotAskAgain() {
        enrol {
            waitUntil("the ask on the success screen") { fake.asks.get() == 1 }
            fake.held = true // the user allowed it in the dialog
        }
        val (page, _) = settings()
        Thread.sleep(SETTLE_MS)
        closePage(page)
        assertEquals("a double prompt", 1, fake.asks.get())
    }

    @Test
    fun settingsFallback_screenSkipped_asksOnceWhenThePageOpensWithTheLinkOn() {
        starterEnrolled()
        LinkWish(target).wanted = true // the success screen never ran (or was left): only the wish is set
        val (page, _) = settings()
        waitUntil("the fallback ask") { fake.asks.get() == 1 }
        closePage(page)
        val (again, _) = settings()
        Thread.sleep(SETTLE_MS)
        closePage(again)
        assertEquals("the fallback asked a second time", 1, fake.asks.get())
    }

    @Test
    fun settingsWithTheLinkOff_doesNotAsk_untilTheSwitchIsTurnedOn() {
        starterEnrolled()
        val (page, link) = settings()
        Thread.sleep(SETTLE_MS)
        assertEquals("asked with the link off", 0, fake.asks.get())
        instrumentation.runOnMainSync { link.performClick() }
        waitUntil("the ask after the switch on") { fake.asks.get() == 1 }
        closePage(page)
    }

    private fun starterEnrolled() {
        EnrolStarter.testStarter =
            object : EnrolStarter by starter {
                override fun enrolled(): Boolean = true
            }
    }
}

private const val NEW_TASK = Intent.FLAG_ACTIVITY_NEW_TASK
private const val WAIT_MS = 15_000L
private const val POLL_MS = 100L
private const val SETTLE_MS = 1_500L
private const val MAX_SERVICES = 50
private const val FINGERPRINT = "T1345 0000 0000 0002"
private const val DEVICE_ID = "dev-t1345-ask"
