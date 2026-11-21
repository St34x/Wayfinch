// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import android.app.Activity
import android.app.ActivityManager
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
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
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkSession
import app.hudcompanion.service.LinkSessions
import app.hudcompanion.service.LinkWish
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
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.371 [operator 2026-11-04] on a device: a revocation while the app runs stops the link service, clears the link
 * wish (no restart of the dead identity: a later service start opens nothing) and, with the Prototype screen open,
 * opens the enrolment screen (paste input, no link) and closes Prototype. Planted negatives: a session that ends
 * without a revocation keeps the wish, so the next start opens it again (the retry the clear prevents), and a phone
 * that reads as enrolled stays on Prototype.
 */
class RevokedLinkInstrumentedTest {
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

        override fun send(text: String): String? = null
    }

    private class Starter(
        private val phoneEnrolled: Boolean,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = phoneEnrolled

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("no enrolment attempt in this test")
    }

    /** A session that ends itself when told, revoked or not. */
    private class Ending(
        override val revoked: Boolean,
    ) : LinkSession {
        val opens = AtomicInteger()

        @Volatile var end: () -> Unit = {}

        override fun open(ended: () -> Unit) {
            opens.incrementAndGet()
            end = ended
        }

        override fun close() = Unit
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()
    private val opened = mutableListOf<Activity>()

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
    }

    @After
    fun tearDown() {
        opened.forEach { instrumentation.runOnMainSync { it.finish() } }
        monitors.forEach { instrumentation.removeMonitor(it) }
        LinkServiceKit.stop()
        EnrolStarter.testStarter = null
        LinkSessions.testSession = null
        ProtoProcess.install(null)
        LinkWish(target).wanted = false
        scope.cancel()
    }

    private fun monitor(name: String) = instrumentation.addMonitor(name, null, false).also { monitors += it }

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

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRuns(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    /** What the system's restart after a kill does: a start with no action reads the wish. */
    private fun restart() = target.startForegroundService(Intent(target, LinkService::class.java))

    private fun endedSession(revoked: Boolean): Ending {
        val session = Ending(revoked).also { LinkSessions.testSession = it }
        assertTrue(LinkService.startLink(target))
        within("the session opened") { session.opens.get() == 1 }
        session.end()
        within("the service stopped") { !serviceRuns() }
        return session
    }

    @Test
    fun aRevokedSessionStopsTheServiceClearsTheWishAndNothingReopensIt() {
        val session = endedSession(revoked = true)
        assertFalse("the wish survived the revocation", LinkWish(target).wanted)
        restart()
        Thread.sleep(SETTLE_MS)
        within("the restart stopped") { !serviceRuns() }
        assertEquals("the dead identity was reopened", 1, session.opens.get())
    }

    @Test
    fun plantedNegative_aSessionEndedWithoutRevocationKeepsTheWishAndARestartReopens() {
        val session = endedSession(revoked = false)
        assertTrue(LinkWish(target).wanted)
        restart()
        within("the restart reopened the session") { session.opens.get() == 2 }
    }

    private fun revokeWithPrototypeOpen(phoneEnrolled: Boolean): ActivityScenario<PrototypeActivity> {
        EnrolStarter.testStarter = Starter(phoneEnrolled)
        val link = Link()
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        val controller = ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers)
        ProtoProcess.install(controller)
        assertTrue(LinkService.startLink(target))
        within("the link started") { link.starts.get() == 1 }
        val screen = ActivityScenario.launch(PrototypeActivity::class.java)
        link.status.value = LinkStatus(LinkState.REVOKED)
        within("revoked") { controller.revoked }
        return screen
    }

    @Test
    fun aRevocationWithThePrototypeScreenOpenOpensTheEnrolmentScreen() {
        val enrol = monitor(EnrollActivity::class.java.name)
        revokeWithPrototypeOpen(phoneEnrolled = false).use { screen ->
            val opened = checkNotNull(enrol.waitForActivityWithTimeout(LONG_MS)) { "no enrolment screen" }
            this.opened += opened
            assertNull("the enrolment screen got a link", opened.intent.data)
            within("Prototype closed") { screen.state == Lifecycle.State.DESTROYED }
            within("the service stopped") { !serviceRuns() }
            assertFalse("the wish survived the revocation", LinkWish(target).wanted)
        }
    }

    @Test
    fun plantedNegative_aPhoneThatReadsEnrolledStaysOnThePrototypeScreen() {
        val enrol = monitor(EnrollActivity::class.java.name)
        revokeWithPrototypeOpen(phoneEnrolled = true).use { screen ->
            assertNull("the enrolment screen opened", enrol.waitForActivityWithTimeout(SHORT_MS))
            assertEquals(Lifecycle.State.RESUMED, screen.state)
        }
    }

    private companion object {
        const val WAIT_S = 20L
        const val POLL_MS = 100L
        const val SETTLE_MS = 2_000L
        const val LONG_MS = 10_000L
        const val SHORT_MS = 2_000L
        const val MAX_SERVICES = 50
    }
}
