// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.348, the always-on rows of the API 36 suite that no other class holds (the map of every row to its class is in
 * the operator's private phone checklist): the Settings `Link` switch off (it calls [LinkService.stop]: link
 * closed, notification gone, a restart opens nothing), `am kill` with the link up (a foreground service is not
 * "safe to kill"), and a BLE drop of the glasses (`FakeGlassesText`) through the real [GlassesController] and
 * [GlassesReconnect]: reconnecting, then up, while the service and the server link are untouched. The real kill and
 * force-stop end the instrumentation too, so those two are phone rows (BG-05: B4, B5 of the checklist).
 */
class AlwaysOnPathInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private val session = GlassesSession()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val fakes = CopyOnWriteArrayList<FakeGlassesText>()
    private lateinit var glasses: GlassesController

    @Before
    fun setUp() {
        // the permission stays granted (a revoke kills the process): without it activeNotifications is always empty
        instrumentation.uiAutomation.grantRuntimePermission(target.packageName, Manifest.permission.POST_NOTIFICATIONS)
        LinkWish(target).wanted = false
        GlassesWish(target).wanted = false
        lateinit var controller: GlassesController // the policy's attempt is this controller's connect
        val reconnect =
            GlassesReconnect(SystemClock::elapsedRealtime, ScopeTimer(scope), GlassesWish(target)) {
                controller.attempt()
            }
        controller = GlassesController({ FakeGlassesText().also { fakes += it } }, scope, reconnect)
        glasses = controller
        session.glasses = glasses
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { LinkService.stop(target) }
        runCatching { within("the service gone", WAIT_S) { linkServices().isEmpty() } }
        instrumentation.runOnMainSync { glasses.release() }
        scope.cancel()
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
        GlassesWish(target).wanted = false
        // the glasses hold is process-wide (LinkService.glassesHeld): Stop keeps it, so the next class found a service
        LinkService.holdForGlasses(target, false)
        within("the glasses hold released, the service gone", WAIT_S) {
            !LinkService.glassesHeld && linkServices().isEmpty()
        }
    }

    @Test
    fun theLinkSwitchOff_closesTheLink_removesTheNotification_andARestartOpensNothing() {
        LinkService.startLink(target)
        within("the link opened", WAIT_S) { session.opens.get() == 1 }
        within("the service in the foreground", WAIT_S) { linkServices().singleOrNull()?.foreground == true }
        within("the foreground notification posted (service record and one active notification)", WAIT_S) {
            foregroundRecord() && notifications() == 1
        }
        // what the Settings switch does when it is turned off (LinkSettingsActivity.turned)
        assertTrue("the app's Stop was refused", LinkService.stop(target))
        within("the link closed", WAIT_S) { session.closes.get() == 1 }
        within("the service ended", WAIT_S) { linkServices().isEmpty() }
        within("the notification gone", WAIT_S) { notifications() == 0 }
        assertFalse("the switch off left the wish set", LinkWish(target).wanted)
        // the user gave up the glasses too (on main, after the session's connect and release): the case of a restart
        // while the glasses are still wanted is not pinned here
        instrumentation.runOnMainSync { GlassesWish(target).wanted = false }
        // the system's restart of a sticky service: a start with no action of ours
        target.startForegroundService(Intent(target, LinkService::class.java))
        Thread.sleep(SETTLE_MS)
        assertEquals("a restart after the switch off opened the link", 1, session.opens.get())
        within("a restart after the switch off left a service", WAIT_S) { linkServices().isEmpty() }
        // not a wait: a late repost after the stop (the sleep above is long enough to see it) must fail the row
        assertEquals("a restart after the switch off left a notification", 0, notifications())
    }

    @Test
    fun amKill_withTheLinkUp_leavesTheForegroundServiceAndTheLinkAlone() {
        LinkService.startLink(target)
        within("the link opened", WAIT_S) { session.opens.get() == 1 }
        within("the service in the foreground", WAIT_S) { linkServices().singleOrNull()?.foreground == true }
        val pid = Process.myPid()
        shell("am kill ${target.packageName}")
        Thread.sleep(SETTLE_MS)
        assertEquals("am kill killed the process of a foreground service", pid, Process.myPid())
        assertTrue("the service left the foreground", linkServices().singleOrNull()?.foreground == true)
        assertEquals("am kill closed the link", 0, session.closes.get())
        assertEquals("am kill opened the link again", 1, session.opens.get())
        assertTrue("am kill cleared the wish", LinkWish(target).wanted)
    }

    @Test
    fun aBleDrop_goesReconnectingThenUp_andTheServiceAndTheServerLinkAreUntouched() {
        LinkService.startLink(target)
        within("the link opened and the glasses asked to connect", WAIT_S) { fakes.size == 1 && connects() == 1 }
        val fake = fakes.single()
        fake.setState(GlassesTextState.CONNECTING)
        fake.setState(GlassesTextState.CONNECTED)
        within("the glasses up", WAIT_S) { glasses.state.value == GlassesTextState.CONNECTED }
        // the BLE link drops: down, the user still wants the glasses, the policy's timer (2 s) arms the next attempt
        fake.setState(GlassesTextState.DISCONNECTED)
        within("the drop shown", WAIT_S) { glasses.state.value == GlassesTextState.DISCONNECTED }
        assertTrue("the wish for the glasses was cleared by a drop", GlassesWish(target).wanted)
        within("the reconnect attempt", RECONNECT_S) { connects() == 2 }
        fake.setState(GlassesTextState.CONNECTING)
        within("reconnecting shown", WAIT_S) { glasses.state.value == GlassesTextState.CONNECTING }
        fake.setState(GlassesTextState.CONNECTED)
        within("the glasses up again", WAIT_S) { glasses.state.value == GlassesTextState.CONNECTED }
        instrumentation.runOnMainSync { glasses.show("back") }
        assertTrue("no text reached the glasses after the reconnect", fake.calls.any { it.text == "back" })
        assertTrue("the service left the foreground", linkServices().singleOrNull()?.foreground == true)
        assertEquals("the BLE drop reopened the server link", 1, session.opens.get())
        assertEquals("the BLE drop closed the server link", 0, session.closes.get())
    }

    private fun connects() = fakes.sumOf { f -> f.calls.count { it.kind == FakeGlassesText.Kind.CONNECT } }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun linkServices(): List<ActivityManager.RunningServiceInfo> =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .filter { it.service.className == LinkService::class.java.name }

    private fun notifications() =
        target
            .getSystemService(NotificationManager::class.java)
            .activeNotifications
            .count { it.id == LinkService.NOTIFICATION_ID }

    /** The service record says foreground with the notification id (a whole number: id 1 is not 10..19). */
    private fun foregroundRecord(): Boolean {
        val dump = shell("dumpsys activity services ${target.packageName}/${LinkService::class.java.name}")
        val id = Regex("foregroundId=${LinkService.NOTIFICATION_ID}\\b")
        return "isForeground=true" in dump && id.containsMatchIn(dump)
    }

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

    /** The variant's link in short: `open` asks the glasses controller to connect (on main), `close` releases it. */
    private inner class GlassesSession : LinkSession {
        val opens = AtomicInteger()
        val closes = AtomicInteger()
        lateinit var glasses: GlassesController

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
            main.post { glasses.connect() }
        }

        override fun close() {
            closes.incrementAndGet()
            main.post { glasses.release() }
        }
    }

    private companion object {
        const val WAIT_S = 20L
        const val RECONNECT_S = 30L
        const val SETTLE_MS = 3_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
