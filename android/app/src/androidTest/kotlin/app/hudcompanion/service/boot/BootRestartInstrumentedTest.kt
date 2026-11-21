// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service.boot

import android.app.ActivityManager
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.debug.proto.ProtoController
import app.hudcompanion.debug.proto.ProtoDispatchers
import app.hudcompanion.debug.proto.ProtoGlasses
import app.hudcompanion.debug.proto.ProtoLink
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.LinkService
import app.hudcompanion.service.LinkServiceKit
import app.hudcompanion.service.LinkWish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.346 on the API 36 emulator (E42, E46; SEC-SPEC-17 `ForeignBroadcastCannotStartServiceTest`,
 * `BootReceiverStartsOnlyWhenOptedInTest`): the receiver given a system action starts the real [LinkService] once
 * when opted in, wanted and enrolled; opted out, revoked, not enrolled or the link off: no service. Another sender's
 * explicit intent with a foreign action starts nothing and writes nothing, and the platform refuses the real action
 * from an app (protected broadcast). A real reboot / update is the operator's phone row (T1.348).
 */
class BootRestartInstrumentedTest {
    private class Link : ProtoLink {
        val starts = AtomicInteger()
        val status = MutableStateFlow(LinkStatus())
        override val state: StateFlow<LinkStatus> = status
        override val messages: Flow<MsgOutBody> = emptyFlow()
        override val refusals: Flow<LaneRefusal> = emptyFlow()

        override fun start() {
            starts.incrementAndGet()
            status.update { LinkStatus(started = true) }
        }

        override fun stop() = status.update { it.copy(connected = false, started = false) }

        override fun send(text: String): String? = null
    }

    private class Identity(
        private val enrolled: Boolean = true,
        private val revoked: Boolean = false,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolled

        override fun revoked(): Boolean = revoked

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("never enrols")
    }

    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val link = Link()

    @Before
    fun setUp() {
        LinkServiceKit.stop()
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.Default)
        ProtoProcess.install(ProtoController(link, ProtoGlasses({ FakeGlassesText() }, scope), dispatchers))
    }

    @After
    fun tearDown() {
        LinkServiceKit.stop()
        LinkWish(target).wanted = false
        BootOptIn(target).enabled = false
        EnrolStarter.testStarter = null
        ProtoProcess.install(null)
        scope.cancel()
    }

    private fun given(
        optIn: Boolean = true,
        wish: Boolean = true,
        identity: Identity = Identity(),
    ) {
        BootOptIn(target).enabled = optIn
        LinkWish(target).wanted = wish
        EnrolStarter.testStarter = identity
    }

    private fun boot(action: String = Intent.ACTION_BOOT_COMPLETED) =
        BootRestartReceiver().onReceive(target, Intent(action))

    @Test
    fun optedInWantedEnrolled_bothSystemActionsStartTheLinkOnce() {
        listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED).forEachIndexed { i, action ->
            given()
            boot(action)
            waitUntil("the service runs after $action") { serviceRunning() && link.starts.get() == i + 1 }
            LinkServiceKit.stop()
        }
    }

    @Test
    fun optedOutRevokedNotEnrolledOrLinkOff_nothingStarts() {
        val cases =
            listOf(
                { given(optIn = false) },
                { given(identity = Identity(revoked = true)) },
                { given(identity = Identity(enrolled = false)) },
                { given(wish = false) },
            )
        cases.forEachIndexed { i, case ->
            case()
            boot()
            Thread.sleep(QUIET_MS)
            assertTrue("case $i started a service", !serviceRunning())
            assertEquals("case $i started the link", 0, link.starts.get())
        }
    }

    @Test
    fun foreignExplicitIntent_startsNothingAndWritesNothing() {
        given()
        target.sendBroadcast(Intent("app.hudcompanion.test.FOREIGN").setClass(target, BootRestartReceiver::class.java))
        Thread.sleep(QUIET_MS)
        assertTrue("a foreign action started the service", !serviceRunning())
        assertEquals(0, link.starts.get())
        assertTrue("the opt-in changed", BootOptIn(target).enabled)
        assertTrue("the wish changed", LinkWish(target).wanted)
    }

    @Test
    fun theRealActionFromAnApp_isRefusedByThePlatform() {
        given()
        listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED).forEach { action ->
            val explicit = Intent(action).setClass(target, BootRestartReceiver::class.java)
            assertThrows(SecurityException::class.java) { target.sendBroadcast(explicit) }
        }
        Thread.sleep(QUIET_MS)
        assertTrue("an app's broadcast started the service", !serviceRunning())
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRunning(): Boolean =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

    private fun waitUntil(
        what: String,
        condition: () -> Boolean,
    ) {
        val end = SystemClock.elapsedRealtime() + START_MS
        while (!condition() && SystemClock.elapsedRealtime() < end) Thread.sleep(POLL_MS)
        assertTrue("timed out: $what", condition())
    }

    private companion object {
        const val START_MS = 5_000L
        const val QUIET_MS = 2_000L
        const val POLL_MS = 50L
        const val MAX_SERVICES = 50
    }
}
