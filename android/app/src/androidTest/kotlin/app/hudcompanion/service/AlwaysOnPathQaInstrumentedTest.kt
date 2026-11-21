// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.348 QA: what the `AlwaysOnPathInstrumentedTest` evidence does and does not prove. The service-record probe
 * (`dumpsys activity services`, used because `activeNotifications` is empty without POST_NOTIFICATIONS) must be
 * false with no service and true while the link runs; and `am kill` leaves an instrumented process alone with or
 * without any service, so the process id check of the `am kill` row says nothing about the foreground service.
 */
class AlwaysOnPathQaInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val opens = AtomicInteger()

    @Before
    fun setUp() {
        LinkWish(target).wanted = false
        LinkSessions.testSession =
            object : LinkSession {
                override fun open(ended: () -> Unit) {
                    opens.incrementAndGet()
                }

                override fun close() = Unit
            }
    }

    @After
    fun tearDown() {
        runCatching { LinkService.stop(target) }
        runCatching { within("the service gone") { !serviceRunning() } }
        LinkSessions.testSession = null
        LinkWish(target).wanted = false
        GlassesWish(target).wanted = false
        // the glasses hold is process-wide (LinkService.glassesHeld): Stop keeps it, so the next class found a service
        LinkService.holdForGlasses(target, false)
        within("the glasses hold released, the service gone") { !LinkService.glassesHeld && !serviceRunning() }
    }

    @Test
    fun theServiceRecordProbe_isFalseWithNoService_trueWhileTheLinkRuns_falseAfterStop() {
        assertFalse("no service yet but the record shows foreground", foregroundRecord())
        LinkService.startLink(target)
        within("the link opened") { opens.get() == 1 }
        within("the record shows the foreground service") { foregroundRecord() }
        assertTrue(LinkService.stop(target))
        within("the record is gone after Stop") { !foregroundRecord() }
    }

    @Test
    fun amKill_withNoServiceAtAll_alsoLeavesTheInstrumentedProcessAlive() {
        val pid = Process.myPid()
        shell("am kill ${target.packageName}")
        Thread.sleep(SETTLE_MS)
        assertEquals("am kill ended the instrumented process", pid, Process.myPid())
        assertFalse(serviceRunning())
    }

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    private fun foregroundRecord(): Boolean {
        val dump = shell("dumpsys activity services ${target.packageName}/${LinkService::class.java.name}")
        return "isForeground=true" in dump && "foregroundId=${LinkService.NOTIFICATION_ID}" in dump
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun serviceRunning() =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }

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

    private companion object {
        const val WAIT_S = 20L
        const val SETTLE_MS = 3_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
