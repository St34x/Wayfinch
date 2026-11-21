// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Surface
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.PrototypeActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.343, the edges of the always-on link on a device: a fresh store wants no link, a restart after a kill with no wish
 * (the enrolment attempt died with the process) leaves nothing running, rapid `Stop`/start ends consistent, a `Stop`
 * while the screen is open, a rotation, and exactly one service and one notification. The session is a counting
 * stand-in (a debuggable build has no enrolled link).
 */
class LinkServiceEdgesInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val session = CountingSession()
    private val loops =
        InstrumentationRegistry.getArguments().getString("raceLoops")?.toIntOrNull() ?: RACE_LOOPS

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
        LinkSessions.testSession = session
    }

    @After
    fun tearDown() {
        runCatching { stop() }
        runCatching { within("the service gone", WAIT_S) { linkServices().isEmpty() } }
        runCatching { instrumentation.uiAutomation.setRotation(UNFREEZE_ROTATION) }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
    }

    @Test
    fun aFreshStoreWantsNoLink_aStickyRestartOpensNothingAndLeavesNoNotification() {
        val prefs = target.getSharedPreferences("link_service", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertFalse("a fresh store wants the link", LinkWish(target).wanted)
        target.startForegroundService(Intent(target, LinkService::class.java))
        within("the restart with no wish stopped the service", WAIT_S) { linkServices().isEmpty() }
        assertEquals("a restart with no wish opened the link", 0, session.opens.get())
        within("the notification is gone", WAIT_S) { notifications().isEmpty() }
    }

    @Test
    fun anEnrolStartWithNoAttempt_stopsItselfAndOpensNoLink() {
        // what a restart after a kill during the enrolment looks like: the attempt died with the process
        target.startForegroundService(Intent(target, LinkService::class.java).setAction(LinkService.ACTION_ENROL))
        within("the idle enrol start stopped the service", WAIT_S) { linkServices().isEmpty() }
        assertEquals(0, session.opens.get())
        within("the notification is gone", WAIT_S) { notifications().isEmpty() }
    }

    @Test
    fun rapidStartAndStop_endsWithTheLinkOpenWhenStartWasLast() {
        if (loops == 0) return
        repeat(loops) {
            link()
            stop()
        }
        link()
        runCatching { within("the link open", WAIT_S) { linkServices().size == 1 && session.isOpen() } }
        val state = "services=${linkServices().size} opens=${session.opens.get()} closes=${session.closes.get()}"
        assertTrue("a Stop/start race left the wanted link dead: $state", linkServices().size == 1 && session.isOpen())
        assertTrue("the wish was lost", LinkWish(target).wanted)
    }

    @Test
    fun rapidStartAndStop_endsClosedWhenStopWasLast() {
        if (loops == 0) return
        repeat(loops) {
            link()
            stop()
        }
        within("the service gone", WAIT_S) { linkServices().isEmpty() }
        Thread.sleep(SETTLE_MS)
        assertFalse("Stop left the wish set", LinkWish(target).wanted)
        assertEquals("a link stayed open after Stop", 0, session.opens.get() - session.closes.get())
        assertTrue(notifications().isEmpty())
    }

    @Test
    fun repeatedStartsAndAnIdleEnrolStart_leaveOneServiceAndOneNotification() {
        repeat(REPEATS) { link() }
        target.startForegroundService(Intent(target, LinkService::class.java).setAction(LinkService.ACTION_ENROL))
        within("the link open", WAIT_S) { session.isOpen() }
        Thread.sleep(SETTLE_MS)
        assertEquals("not exactly one service", 1, linkServices().size)
        // activeNotifications is empty on API 33+ without POST_NOTIFICATIONS (T1.345): read the service record
        val dump = shell("dumpsys activity services ${target.packageName}/${LinkService::class.java.name}")
        val one = "isForeground=true" in dump && "foregroundId=1" in dump
        assertTrue("not one foreground notification (id 1): $dump", one)
        assertTrue("more than one notification: ${notifications()}", notifications().size <= 1)
        assertEquals("the link was opened more than once", 1, session.opens.get())
        assertTrue("not foreground", linkServices().single().foreground)
    }

    @Test
    fun theInAppStopWhileTheScreenIsOpen_closesTheLinkAndLeavesTheScreen() {
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use { screen ->
            within("the link open", WAIT_S) { session.isOpen() }
            assertTrue("the app's Stop was refused", LinkService.stop(target))
            within("Stop closed the link", WAIT_S) { session.closes.get() == 1 }
            within("Stop ended the service", WAIT_S) { linkServices().isEmpty() }
            assertEquals("Stop closed the screen", Lifecycle.State.RESUMED, screen.state)
            assertFalse("Stop left the wish set", LinkWish(target).wanted)
            assertTrue("the notification stayed", notifications().isEmpty())
        }
    }

    @Test
    fun recreatingAndRotatingTheScreen_neverClosesOrReopensTheLink() {
        LinkService.startLink(target) // the screen has no link control (T1.345): the test asks as Settings does
        ActivityScenario.launch(PrototypeActivity::class.java).use { screen ->
            within("the link open", WAIT_S) { session.isOpen() }
            repeat(REPEATS) { screen.recreate() }
            instrumentation.uiAutomation.setRotation(Surface.ROTATION_90)
            Thread.sleep(SETTLE_MS)
            instrumentation.uiAutomation.setRotation(Surface.ROTATION_0)
            Thread.sleep(SETTLE_MS)
            assertNotNull(screen.state)
            assertEquals("a rotation reopened the link", 1, session.opens.get())
            assertEquals("a rotation closed the link", 0, session.closes.get())
            assertEquals(1, linkServices().size)
        }
    }

    @Test
    fun stopWhileTheSessionIsStillInARequest_endsTheServiceAndClosesWhenTheRequestReturns() {
        val held = CountDownLatch(1)
        session.inFlight = held
        link()
        within("the request in flight", WAIT_S) { session.opens.get() == 1 }
        stop()
        within("Stop ended the service while the request waits", WAIT_S) { linkServices().isEmpty() }
        assertFalse("Stop left the wish set", LinkWish(target).wanted)
        held.countDown()
        within("the session closed after the request returned", WAIT_S) { session.closes.get() == 1 }
        Thread.sleep(SETTLE_MS)
        assertTrue("the late answer revived the service", linkServices().isEmpty())
        assertEquals("the late answer reopened the link", 1, session.opens.get())
    }

    private fun link() {
        LinkService.startLink(target)
    }

    private fun stop() {
        LinkService.stop(target)
    }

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

    private fun notifications() = target.getSystemService(NotificationManager::class.java).activeNotifications.toList()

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

    /** The link stand-in: counts `open` and `close` and nothing else. */
    private class CountingSession : LinkSession {
        val opens = AtomicInteger()
        val closes = AtomicInteger()

        /** When set, `open` blocks on it: an in-flight request the owner of the session is still waiting for. */
        @Volatile var inFlight: CountDownLatch? = null

        fun isOpen() = opens.get() - closes.get() == 1

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
            inFlight?.await(HOLD_S, TimeUnit.SECONDS)
        }

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private companion object {
        const val WAIT_S = 20L
        const val SETTLE_MS = 2_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
        const val RACE_LOOPS = 25 // 25 start/Stop pairs; a `raceLoops` instrumentation argument overrides it
        const val REPEATS = 3
        const val HOLD_S = 60L
        const val UNFREEZE_ROTATION = -2 // UiAutomation.ROTATION_UNFREEZE: the rotation follows the sensor again
    }
}
